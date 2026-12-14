package com.tellenn.artifacts.pilot.jobs

/**
 * What a job is working toward in the current pass (roadmap #23): the job
 * calls [say] whenever the pass picks a branch, so the character's objective
 * names the real intent ("Je fais une tâche", "Je récolte ash_wood pour
 * fabriquer ash_plank") instead of a static role label. The last label wins.
 *
 * The engine owns the lifecycle: it publishes each label on the
 * [com.tellenn.artifacts.pilot.ObjectiveTracker] and clears it when the pass
 * ends, so a stale objective never outlives its pass.
 */
fun interface PassObjective {

	/** Replace the character's current job objective with [label]. */
	fun say(label: String)

	companion object {
		/** A reporter that keeps nothing: tests and callers that do not care. */
		val NONE: PassObjective = PassObjective { }
	}
}
