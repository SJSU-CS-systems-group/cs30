package com.cs30.server.models

import jakarta.persistence.*
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.UUID.randomUUID

@Entity
@Table(name = "problems")
data class Problem(
    @Id
    val id: String = randomUUID().toString(),
    val name: String = "",
    var language: String = "",
    var note: String? = null,
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lab_id")
    var lab: ScheduledLab? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Problem) return false
        return id == other.id
    }

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "Problem(id='$id', name='$name', language='$language')"
}

@Entity
@Table(name = "scheduled_labs")
data class ScheduledLab(
    @Id
    val id: String = randomUUID().toString(),
    val labNumber: Int = 0,
    var startDateTime: LocalDateTime = LocalDateTime.now(),
    var endDateTime: LocalDateTime = LocalDateTime.now(),
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "course_id")
    var course: Course? = null,
    @OneToMany(mappedBy = "lab", cascade = [CascadeType.ALL], orphanRemoval = true, fetch = FetchType.EAGER)
    val problems: MutableList<Problem> = mutableListOf()
) {
    /**
     * Whether the lab is currently active based on current time vs start/end times.
     * startDateTime/endDateTime are stored in UTC, so "now" must be too.
     */
    @get:Transient
    val isActive: Boolean
        get() = LocalDateTime.now(ZoneOffset.UTC).let { now -> now >= startDateTime && now <= endDateTime }

    /** Whether the lab has already ended */
    @get:Transient
    val isPast: Boolean
        get() = LocalDateTime.now(ZoneOffset.UTC) > endDateTime
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ScheduledLab) return false
        return id == other.id
    }

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "ScheduledLab(id='$id', labNumber=$labNumber)"

    fun addProblem(problem: Problem) {
        problems.add(problem)
        problem.lab = this
    }

    fun removeProblem(problem: Problem) {
        problems.remove(problem)
        problem.lab = null
    }
}

@Entity
@Table(name = "courses")
data class Course(
    @Id
    val id: String = randomUUID().toString(),
    /**
     * Unique across the server: the one identifier for this section of a course, with the term and
     * section encoded in it (e.g. CS30-F26-S1). Every command and course.yml names a course by it.
     */
    @Column(unique = true, nullable = false)
    val code: String = "",
    /**
     * Names this course's folder (section_N) in the student repo, so it must be unique among the
     * courses that share a studentGitRepo. Not an identifier: [code] is.
     */
    val section: Int = 0,
    var startDate: LocalDateTime = LocalDateTime.now(),
    var endDate: LocalDateTime = LocalDateTime.now(),
    var language: String = "",
    var studentGitRepo: String = "",
    var problemGitRepo: String = "",
    // A section can have several TAs. Stored like students, in its own table, so adding one does
    // not rewrite the course row and the set can grow without a schema change.
    // Eager because CourseAccessService.isTa reads it from a detached Course (the OAuth callback
    // does, among others), where a lazy collection throws LazyInitializationException.
    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "course_tas", joinColumns = [JoinColumn(name = "course_id")])
    @Column(name = "ta_email")
    val taEmails: MutableSet<String> = mutableSetOf(),
    @ElementCollection
    @CollectionTable(name = "course_students", joinColumns = [JoinColumn(name = "course_id")])
    @Column(name = "student_email")
    val students: MutableSet<String> = mutableSetOf(),
    @OneToMany(mappedBy = "course", cascade = [CascadeType.ALL], orphanRemoval = true, fetch = FetchType.EAGER)
    val labs: MutableList<ScheduledLab> = mutableListOf(),
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Course) return false
        return id == other.id
    }

    override fun hashCode(): Int = id.hashCode()

    override fun toString(): String = "Course(id='$id', code='$code', section=$section)"

    fun addLab(lab: ScheduledLab) {
        labs.add(lab)
        lab.course = this
    }

    fun removeLab(lab: ScheduledLab) {
        labs.remove(lab)
        lab.course = null
    }
}
