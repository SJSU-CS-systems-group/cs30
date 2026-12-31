package com.cs30.cli

import java.util.concurrent.Callable

/**
 * Every command that works through the server, by the name it is run as, with how to build it
 * from the clients. One table is both the list of commands and the dispatch, so the two cannot
 * drift apart. `serve` and `doctor` are not here: they need no server to reach (see main()).
 */
internal val COMMANDS: Map<String, (ApiClients) -> Callable<Int>> = linkedMapOf(
    // Courses
    AddCourse.NAME to { AddCourse(it.cs30) },
    ChangeEndDate.NAME to { ChangeEndDate(it.cs30) },
    RemoveCourse.NAME to { RemoveCourse(it.cs30) },
    FindCourse.NAME to { FindCourse(it.cs30) },
    ExportCourse.NAME to { ExportCourse(it.cs30) },
    ValidateCourse.NAME to { ValidateCourse(it.cs30) },
    // Students and TAs
    AddStudent.NAME to { AddStudent(it.cs30) },
    RemoveStudent.NAME to { RemoveStudent(it.cs30) },
    FindStudent.NAME to { FindStudent(it.cs30) },
    AddTA.NAME to { AddTA(it.cs30) },
    AddTA.OLD_NAME to { AddTA(it.cs30) },
    RemoveTA.NAME to { RemoveTA(it.cs30) },
    // Labs and problems
    AddLab.NAME to { AddLab(it.cs30) },
    CancelLab.NAME to { CancelLab(it.cs30) },
    UpdateProblemLanguage.NAME to { UpdateProblemLanguage(it.cs30) },
    AddProblem.NAME to { AddProblem(it.cs30) },
    AddProblems.NAME to { AddProblems(it.cs30) },
    RemoveProblem.NAME to { RemoveProblem(it.cs30) },
    // Canvas
    Course2Canvas.NAME to { Course2Canvas(it.cs30, it.canvas) },
    Submissions2Canvas.NAME to { Submissions2Canvas(it.cs30, it.canvas) },
    AddOverride.NAME to { AddOverride(it.cs30) },
    RemoveOverride.NAME to { RemoveOverride(it.cs30) },
    ListOverrides.NAME to { ListOverrides(it.cs30) },
)
