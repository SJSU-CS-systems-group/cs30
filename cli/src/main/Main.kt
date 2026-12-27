package com.cs30.cli

import com.cs30.server.dto.AdminOperationResult
import com.fasterxml.jackson.core.JacksonException
import org.springframework.boot.SpringApplication
import picocli.CommandLine
import picocli.CommandLine.Command
import picocli.CommandLine.Mixin
import picocli.CommandLine.Model.CommandSpec
import picocli.CommandLine.Option
import picocli.CommandLine.Spec
import picocli.CommandLine.Unmatched
import java.io.File
import java.util.concurrent.Callable
import kotlin.system.exitProcess

/**
 * The top of the command tree, for `cs30 --help`, `--version`, and `cs30` on its own. Its
 * subcommands are added from [COMMANDS] (see [topLevelCommandLine]), so the help lists exactly
 * the commands main() runs.
 */
@Command(
    name = "cs30",
    mixinStandardHelpOptions = true,
    version = ["1.0"],
    description = [
        "CS30 Course Management CLI.",
        "Every command but serve works through the cs30 server: give it --server and --token,",
        "or cs30.backend.url and cs30.cli.token in cs30.properties (cs30 doctor sets these up).",
    ],
)
class MainCommand : Runnable {

    // Consumed by main() before any command runs; declared here so they show up in the usage
    // message and are accepted by the command tree.
    @Mixin
    var global: GlobalOptions = GlobalOptions()

    @Spec
    lateinit var spec: CommandSpec

    /** Run with no command at all: say what there is. */
    override fun run() = spec.commandLine().usage(System.out)
}

/** Options main() needs before it picks the command: where the configuration is, and how to reach the server. */
class GlobalOptions {

    @Option(
        names = ["--config"],
        paramLabel = "<path>",
        description = [
            "Configuration file(s) to add to the application configuration, comma-separated.",
            "Defaults to cs30.properties in the standard configuration directories."
        ]
    )
    var config: String? = null

    @Option(names = ["--token"], description = ["CLI token (overrides CS30_ADMIN_TOKEN and any configured value)"])
    var token: String? = null

    @Option(
        names = ["--server"],
        paramLabel = "<url>",
        description = ["cs30 server URL (overrides CS30_BACKEND_URL and cs30.backend.url)"]
    )
    var server: String? = null
}

abstract class BaseCommand {
    @Mixin
    lateinit var cli: CliOptions

    /**
     * Runs an admin operation on the server and reports it: its messages to stdout, its errors as
     * `ERROR:` lines to stderr. Exit code 0 when it reported no errors.
     */
    protected fun report(request: () -> AdminOperationResult): Int = callServer {
        val result = request()
        result.messages.forEach { cli.out(it) }
        result.errors.forEach { cli.err("ERROR: $it") }
        if (result.errors.isEmpty()) 0 else 1
    }

    /** Runs [work], turning a server that cannot be reached, refuses the token, or answers oddly into an `ERROR:` line and exit 1. */
    protected fun callServer(work: () -> Int): Int = try {
        work()
    } catch (e: Cs30ApiException) {
        cli.err("ERROR: ${e.message}")
        1
    } catch (e: JacksonException) {
        cli.err(NOT_JSON_ERROR)
        1
    }
}

fun main(args: Array<String>) {
    // Pick up the global options with picocli before anything starts: which configuration to
    // read, and the server to talk to.
    val global = GlobalOptions()
    val cliArgs = parseGlobalOptions(global, args)
    val configFile = global.config ?: defaultConfigFile()

    when (val name = cliArgs.firstOrNull().orEmpty()) {
        Serve.NAME -> {
            // On success we return rather than exit, leaving the server running
            val serve = Serve().apply { config = configFile }
            val exitCode = standalone(serve, Serve.NAME, cliArgs)
            if (exitCode != CommandLine.ExitCode.OK) exitProcess(exitCode)
        }
        // Setup has to work on a machine with nothing configured yet; only --labs asks the server.
        Doctor.NAME -> {
            val doctor = Doctor().apply { this.configFile = global.config }
            if (cliArgs.contains(Doctor.LABS_FLAG)) doctor.cs30 = clients(global, configFile).cs30
            exitProcess(standalone(doctor, Doctor.NAME, cliArgs))
        }
        in COMMANDS -> {
            if (!isHelpRequested(args)) reportConfiguration(configFile)
            exitProcess(standalone(COMMANDS.getValue(name)(clients(global, configFile)), name, cliArgs))
        }
        else -> {
            if (name.isNotEmpty() && !name.startsWith("-")) {
                System.err.println("ERROR: Unknown command '$name'. Run 'cs30 --help' to see available commands.")
                exitProcess(CommandLine.ExitCode.USAGE)
            }
            exitProcess(topLevelCommandLine().execute(*cliArgs.toTypedArray()))
        }
    }
}

/** The clients the commands talk through, configured from the command line, the environment and [configFile]. */
private fun clients(global: GlobalOptions, configFile: String?) =
    ApiClients(apiSettings(global, System::getenv, readConfigFiles(configFile)))

/**
 * [MainCommand] with every command under it, for help and version output. The commands are built
 * unconfigured, which is enough to describe them.
 */
internal fun topLevelCommandLine(): CommandLine {
    val unconfigured = ApiClients(apiSettings(GlobalOptions(), { null }, emptyMap()))
    val commandLine = CommandLine(MainCommand())
    // One entry per command: an alias (setta) comes with its command's own @Command.
    COMMANDS.values.map { it(unconfigured) }.distinctBy { it::class }.forEach { commandLine.addSubcommand(it) }
    commandLine.addSubcommand(Serve())
    commandLine.addSubcommand(Doctor())
    return commandLine
}

/**
 * Runs [command] on its own, named as the subcommand [name] it is reached by. [args] still has
 * that name in front of the arguments meant for it.
 */
private fun standalone(command: Any, name: String, args: List<String>): Int =
    CommandLine(command)
        .setCommandName("cs30 $name")
        .execute(*args.drop(1).toTypedArray())

/**
 * Says which settings the run is about to use, on the error stream so that it stays out of what
 * a command prints.
 */
private fun reportConfiguration(configFile: String?) {
    if (configFile != null) {
        System.err.println("Configuration: $configFile")
        return
    }

    val looked = configDirectories(System.getProperty("os.name"), System.getProperty("user.home"), System::getenv)
        .joinToString(", ") { File(it, CONFIG_FILE_NAME).path }
    System.err.println(
        "Configuration: no $CONFIG_FILE_NAME found (looked in $looked) - " +
            "run 'cs30 ${Doctor.NAME}' to write one"
    )
}

private val HELP_FLAGS = setOf("-h", "--help", "-V", "--version")

/** Whether [args] ask for usage or version information rather than for a command to be run. */
private fun isHelpRequested(args: Array<String>): Boolean = args.any { it in HELP_FLAGS }

internal const val CONFIG_FILE_NAME = "cs30.properties"

/**
 * The configuration file to use when --config is not given: the first [CONFIG_FILE_NAME] found
 * in the standard configuration directories, the user's before the machine's. Null when there
 * is none, leaving the application on the configuration built into the jar.
 */
internal fun defaultConfigFile(): String? =
    configDirectories(System.getProperty("os.name"), System.getProperty("user.home"), System::getenv)
        .map { File(it, CONFIG_FILE_NAME) }
        .firstOrNull { it.isFile }
        ?.path

/**
 * Where [CONFIG_FILE_NAME] is looked for on [osName], in the order it is looked for. Anything
 * that is not Windows or macOS - including an operating system we don't recognize - is treated
 * as Linux.
 */
internal fun configDirectories(osName: String?, userHome: String?, env: (String) -> String?): List<File> {
    val home = File(userHome ?: ".")
    return when {
        osName.orEmpty().lowercase().startsWith("windows") -> listOfNotNull(
            env("APPDATA")?.takeIf { it.isNotBlank() }?.let { File(it) },
            env("ProgramData")?.takeIf { it.isNotBlank() }?.let { File(it) },
        )
        osName.orEmpty().lowercase().startsWith("mac") -> listOf(
            File(home, "Library/Application Support"),
            File("/Library/Application Support"),
        )
        else -> listOf(
            env("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() }?.let { File(it) }
                ?: File(home, ".config"),
            File("/etc"),
        )
    }
}

/**
 * Fills [global] from [args] and returns the remaining arguments, which belong to the
 * subcommands. Anything picocli does not recognize here is left untouched, so the command it
 * belongs to can parse it - and report any errors in it.
 * internal (rather than private) so MainArgsParsingTest can exercise it directly, without going
 * through main() itself (which would exitProcess() and kill the test JVM).
 */
internal fun parseGlobalOptions(global: GlobalOptions, args: Array<String>): List<String> {
    val cmd = CommandLine(global).setUnmatchedArgumentsAllowed(true)
    return try {
        cmd.parseArgs(*args).unmatched()
    } catch (e: CommandLine.ParameterException) {
        args.toList()
    }
}

/** Starts the web server, which is its own Spring Boot application. */
@Command(
    name = Serve.NAME,
    mixinStandardHelpOptions = true,
    description = ["Start the web server"]
)
class Serve : Callable<Int> {

    @Option(
        names = ["--config"],
        paramLabel = "<path>",
        description = ["Configuration file(s) to run the server with, comma-separated"]
    )
    var config: String? = null

    /** Anything else on the command line, passed to the server as it stands. */
    @Unmatched
    var serverArgs: MutableList<String> = mutableListOf()

    override fun call(): Int {
        val springArgs = mutableListOf<String>()
        // Added to the configuration rather than replacing it, so that the file only has to say
        // what differs from what the jar was built with - the same thing --config means elsewhere
        config?.let { springArgs.add("--spring.config.additional-location=$it") }
        springArgs.addAll(serverArgs)

        println("Starting CS30 server...")
        SpringApplication(com.cs30.server.app.Application::class.java)
            .apply { setDefaultProperties(SERVER_DEFAULTS) }
            .run(*springArgs.toTypedArray())
        return 0
    }

    companion object {
        const val NAME = "serve"

        /**
         * Settings the server needs that a configuration file may still change. Problem uploads
         * (addproblems) carry a whole folder of test data, far past Spring's 1MB-per-file default.
         */
        val SERVER_DEFAULTS: Map<String, Any> = mapOf(
            "spring.servlet.multipart.max-file-size" to "500MB",
            "spring.servlet.multipart.max-request-size" to "500MB",
        )
    }
}
