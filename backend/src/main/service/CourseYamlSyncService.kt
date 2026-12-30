package com.cs30.server.service

import com.cs30.server.models.Course
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/**
 * The student repo whose course.yml needs rewriting. A data class so a set dedupes requests for
 * free: several courses changed in one transaction that share a repo produce one write.
 *
 * The repo path is carried rather than looked up later: removeCourse deletes the row, so by the
 * time the file is written there may be nothing left to read it from.
 */
data class CourseYamlTarget(
    val studentGitRepo: String,
) {
    constructor(course: Course) : this(course.studentGitRepo)
}

/**
 * Keeps `<studentGitRepo>/course.yml` matching the database. The file lists every course whose
 * students' work is stored in that repo, so courses sharing a repo share one file.
 *
 * Every service method that changes course, roster, lab or problem data calls [requestSync]; the
 * file is then regenerated and committed once the transaction commits. Without this the file drifts
 * behind the database, and the next `addcourse --course-file` re-import silently deletes whatever
 * was added in the meantime - which is exactly what issue #252 was.
 *
 * Writing after commit, not during, is the point: a rolled-back transaction must not leave a file
 * claiming a roster that was never saved. One file covers every course in a repo, so requests
 * are deduplicated per transaction and a multi-course command produces a single commit.
 *
 * A course moved to another repo by a re-import is written out of the old repo's file as well
 * (see CourseService.applyCourseFile), so neither file goes stale.
 */
@Service
open class CourseYamlSyncService(
    private val courseYamlService: CourseYamlService,
    private val gitService: GitService,
    private val settings: CourseYamlSyncSettings,
) {
    private val log = LoggerFactory.getLogger(CourseYamlSyncService::class.java)

    private val pending = ThreadLocal<LinkedHashSet<CourseYamlTarget>>()

    fun requestSync(course: Course) = requestSync(CourseYamlTarget(course))

    fun requestSync(target: CourseYamlTarget) {
        if (!settings.enabled) return

        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            // No transaction to wait on (a caller outside the service layer). Write now rather than
            // drop the request - a silently skipped sync is the failure this class exists to prevent.
            syncQuietly(target)
            return
        }

        val batch = pending.get() ?: LinkedHashSet<CourseYamlTarget>().also {
            pending.set(it)
            TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
                // afterCompletion, not afterCommit, so the ThreadLocal is cleared on rollback too:
                // a leaked one would follow this thread into the next request it serves.
                override fun afterCompletion(status: Int) {
                    val targets = pending.get().orEmpty()
                    pending.remove()
                    if (status == TransactionSynchronization.STATUS_COMMITTED) {
                        targets.forEach { syncQuietly(it) }
                    }
                }
            })
        }
        batch.add(target)
    }

    /**
     * Never throws. An exception here would surface from the transaction interceptor to the caller,
     * so a git hiccup would fail a TA's add-student request for a student who was, in fact, added.
     * The database change stands; the stale file is reported instead.
     */
    /**
     * Makes sure the course's file matches the database, for the lab health check. Catches drift no
     * requestSync can see - a psql edit, a hand edit of the file, a swallowed git failure - by
     * regenerating when the file differs. Null when there is nothing to report; never throws.
     */
    fun ensureCurrent(course: Course): String? {
        val target = CourseYamlTarget(course)
        if (!settings.enabled || target.studentGitRepo.isBlank() || !gitService.repositoryExists(target.studentGitRepo)) {
            return null
        }
        return try {
            val expected = courseYamlService.render(courseYamlService.findCoursesInRepo(target.studentGitRepo))
            val file = java.io.File(target.studentGitRepo, settings.fileName)
            if (file.isFile && file.readText() == expected) return null
            sync(target)
            "${settings.fileName} was stale - regenerated and committed"
        } catch (e: Exception) {
            log.error("[course-yaml-sync] health check could not regenerate {} in {}", settings.fileName, target.studentGitRepo, e)
            "${settings.fileName} is stale and could not be regenerated: ${e.message}"
        }
    }

    private fun syncQuietly(target: CourseYamlTarget) {
        try {
            sync(target)
        } catch (e: Throwable) {
            log.error(
                "[course-yaml-sync] could not write {} to {} - the database change WAS applied, so " +
                    "the file is now stale; re-run `cs30 exportcourse` to regenerate it",
                settings.fileName, target.studentGitRepo, e
            )
        }
    }

    /**
     * Not annotated: this is reached by self-invocation, which bypasses the proxy, so a
     * @Transactional here would do nothing. CourseYamlService.findCoursesInRepo carries the
     * REQUIRES_NEW that this phase needs.
     */
    open fun sync(target: CourseYamlTarget) {
        if (target.studentGitRepo.isBlank()) {
            log.warn("[course-yaml-sync] a course has no studentGitRepo, so its {} cannot be kept up to date", settings.fileName)
            return
        }
        if (!gitService.repositoryExists(target.studentGitRepo)) {
            log.warn("[course-yaml-sync] no git repository at {}, skipping {}", target.studentGitRepo, settings.fileName)
            return
        }

        val sections = courseYamlService.findCoursesInRepo(target.studentGitRepo)
        if (sections.isEmpty()) {
            // Every course in the repo was deleted. Leaving the file behind would let someone
            // re-create them from a roster nobody is maintaining any more.
            if (settings.removeOnEmpty) {
                gitService.removeFileFromRepo(
                    target.studentGitRepo, settings.fileName,
                    "${settings.commitMessage} (no courses left)"
                )
                log.info("[course-yaml-sync] removed {} from {} (no courses left)", settings.fileName, target.studentGitRepo)
            }
            return
        }

        gitService.saveTextToRepo(
            target.studentGitRepo,
            settings.fileName,
            courseYamlService.render(sections),
            settings.commitMessage
        )
        log.info("[course-yaml-sync] wrote {} to {} ({} courses)", settings.fileName, target.studentGitRepo, sections.size)
    }
}
