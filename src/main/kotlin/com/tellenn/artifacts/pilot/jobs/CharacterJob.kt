package com.tellenn.artifacts.pilot.jobs

/**
 * A job: the definition of what a character's control loop does, based on its
 * [com.tellenn.artifacts.pilot.CharacterRole]. One job file per role; the
 * character engine will run the job of the character's role in its loop
 * ("thread") via [com.tellenn.artifacts.engine.CharacterManager].
 *
 * The contract (what a job exposes to the engine: an entry point, a way to
 * react to inter-character messages and world events, and so on) is defined
 * together with the engine — deliberately not fixed yet.
 */
interface CharacterJob
