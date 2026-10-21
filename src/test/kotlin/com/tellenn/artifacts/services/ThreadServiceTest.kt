package com.tellenn.artifacts.services

import com.tellenn.artifacts.config.CharacterConfig
import com.tellenn.artifacts.jobs.AlchemistJob
import com.tellenn.artifacts.jobs.CrafterJob
import com.tellenn.artifacts.jobs.FighterJob
import com.tellenn.artifacts.jobs.MinerJob
import com.tellenn.artifacts.jobs.WoodworkerJob
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class ThreadServiceTest {

    private lateinit var crafterJob: CrafterJob
    private lateinit var fighterJob: FighterJob
    private lateinit var alchemistJob: AlchemistJob
    private lateinit var minerJob: MinerJob
    private lateinit var woodworkerJob: WoodworkerJob
    private lateinit var threadService: ThreadService

    private val kepoConfig = CharacterConfig("Kepo", "vip_founder", "miner")

    @BeforeEach
    fun setUp() {
        crafterJob = mock(CrafterJob::class.java)
        fighterJob = mock(FighterJob::class.java)
        alchemistJob = mock(AlchemistJob::class.java)
        minerJob = mock(MinerJob::class.java)
        woodworkerJob = mock(WoodworkerJob::class.java)
        threadService = ThreadService(
            crafterJob, fighterJob, alchemistJob, minerJob, woodworkerJob,
            MissionMetrics(SimpleMeterRegistry())
        )
    }

    @AfterEach
    fun tearDown() {
        threadService.stopAllThreads()
    }

    @Test
    fun `restarts the default behavior when a job dies on a socket timeout`() {
        // given — the first run dies on a SocketTimeoutException (which extends InterruptedIOException),
        // exactly as a timed-out OkHttp POST would surface up the job's call stack.
        val secondRunReached = CountDownLatch(1)
        val runCount = AtomicInteger(0)
        `when`(minerJob.run("Kepo")).thenAnswer {
            if (runCount.incrementAndGet() == 1) {
                throw SocketTimeoutException("timeout")
            }
            secondRunReached.countDown()
            // Keep the second run alive so the thread does not exit on normal completion.
            Thread.sleep(10_000)
        }

        // when
        threadService.startCharacterThread(kepoConfig)

        // then — the thread must come back to life rather than dying permanently.
        assertThat(secondRunReached.await(5, TimeUnit.SECONDS))
            .withFailMessage("Default behavior was not restarted after a socket timeout")
            .isTrue()
    }

    @Test
    fun `redemarre un thread mort des sa premiere instruction et enregistre le nouveau thread`() {
        // given — le job meurt dans sa TOUTE première instruction : à l'ancienne publication
        // (start() avant l'enregistrement dans la map), le thread ne se retrouvait pas lui-même
        // dans characterThreads et ne se redémarrait jamais (personnage mort définitivement).
        val secondRunStarted = CountDownLatch(1)
        val runCount = AtomicInteger(0)
        val secondRunThread = AtomicReference<Thread?>(null)
        `when`(minerJob.run("Kepo")).thenAnswer {
            if (runCount.incrementAndGet() == 1) {
                throw IllegalStateException("boom immediate")
            }
            secondRunThread.set(Thread.currentThread())
            secondRunStarted.countDown()
            // Garde le second run vivant pour pouvoir vérifier que c'est bien lui qui est enregistré.
            Thread.sleep(10_000)
        }

        // when
        assertThat(threadService.startCharacterThread(kepoConfig)).isTrue()

        // then — le redémarrage a eu lieu et une seule entrée est enregistrée
        assertThat(secondRunStarted.await(5, TimeUnit.SECONDS))
            .withFailMessage("Le thread mort dans sa première instruction n'a jamais été redémarré")
            .isTrue()
        assertThat(threadService.getActiveThreadCount()).isEqualTo(1)

        // et la map référence bien le thread qui joue réellement le personnage
        assertThat(threadService.interruptCharacterThread("Kepo")).isTrue()
        val registeredThread = requireNotNull(secondRunThread.get()) { "Le second run n'a pas exposé son thread" }
        registeredThread.join(5_000)
        assertThat(registeredThread.isAlive)
            .withFailMessage("La map référence un autre thread que celui qui joue le personnage")
            .isFalse()
    }

    @Test
    fun `ne redemarre pas le comportement par defaut si une mission prend la main pendant le backoff`() {
        // given — le run meurt après publication de l'entrée : le backoff de 1 s démarre réellement
        val firstRunStarted = CountDownLatch(1)
        val runCount = AtomicInteger(0)
        `when`(minerJob.run("Kepo")).thenAnswer {
            firstRunStarted.countDown()
            if (runCount.incrementAndGet() == 1) {
                Thread.sleep(100)
                throw IllegalStateException("boom")
            }
            Thread.sleep(10_000)
        }

        threadService.startCharacterThread(kepoConfig)
        assertThat(firstRunStarted.await(5, TimeUnit.SECONDS)).isTrue()
        // Mort à ~100 ms, redémarrage théorique à ~1100 ms : on se place au milieu du backoff.
        Thread.sleep(400)

        // when — une mission prend la main pendant le backoff
        assertThat(threadService.reserveCharacter("Kepo")).isTrue()
        Thread.sleep(1500)

        // then — aucun second run par défaut ne doit apparaître en parallèle de la mission
        assertThat(runCount.get())
            .withFailMessage("Le comportement par défaut a redémarré malgré la prise de contrôle de la mission")
            .isEqualTo(1)
    }

    @Test
    fun `stopAllThreads attend la mort reelle des threads avant de vider la map`() {
        // given — le run avale les interruptions ~300 ms (simule un appel HTTP en vol au shutdown)
        val runStarted = CountDownLatch(1)
        val runningThread = AtomicReference<Thread?>(null)
        `when`(minerJob.run("Kepo")).thenAnswer {
            runningThread.set(Thread.currentThread())
            runStarted.countDown()
            val until = System.currentTimeMillis() + 300
            while (System.currentTimeMillis() < until) {
                try {
                    Thread.sleep(50)
                } catch (_: InterruptedException) {
                    // insensible : l'action en vol doit se terminer d'elle-même
                }
            }
        }
        threadService.startCharacterThread(kepoConfig)
        assertThat(runStarted.await(5, TimeUnit.SECONDS)).isTrue()

        // when
        threadService.stopAllThreads()

        // then — le shutdown n'a pas rendu la main sur un thread encore vivant
        val thread = requireNotNull(runningThread.get()) { "Le job n'a pas exposé son thread" }
        assertThat(thread.isAlive)
            .withFailMessage("stopAllThreads est revenu avant la mort réelle du thread (action en vol)")
            .isFalse()
        assertThat(threadService.getActiveThreadCount()).isZero()
    }
}
