package org.hei.shouter.platform

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class SharedPreferencesOwnerPauseStoreTest {
    @Test
    fun pauseAndOneShotClearancePersistAcrossStoreRecreation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("shouter_owner_control", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val firstStore = SharedPreferencesOwnerPauseStore(context)
        assertFalse(firstStore.isPausedForOwner())
        firstStore.setPausedForOwner(true)

        val recreatedStore = SharedPreferencesOwnerPauseStore(context)
        assertTrue(recreatedStore.isPausedForOwner())
        assertTrue(recreatedStore.grantExplicitOwnerClearance())

        val afterClearanceRequest = SharedPreferencesOwnerPauseStore(context)
        assertTrue(afterClearanceRequest.isPausedForOwner())
        assertTrue(afterClearanceRequest.consumeExplicitOwnerClearance())
        assertFalse(afterClearanceRequest.isPausedForOwner())
        assertFalse(afterClearanceRequest.consumeExplicitOwnerClearance())
    }

    @Test
    fun concurrentStoreInstancesCanConsumeClearanceOnlyOnce() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        context.getSharedPreferences("shouter_owner_control", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()

        val setupStore = SharedPreferencesOwnerPauseStore(context)
        setupStore.setPausedForOwner(true)
        assertTrue(setupStore.grantExplicitOwnerClearance())

        val stores = listOf(
            SharedPreferencesOwnerPauseStore(context),
            SharedPreferencesOwnerPauseStore(context)
        )
        val ready = CountDownLatch(stores.size)
        val start = CountDownLatch(1)
        val consumedCount = AtomicInteger(0)
        val workers = stores.map { store ->
            Thread {
                ready.countDown()
                if (start.await(5, TimeUnit.SECONDS) &&
                    store.consumeExplicitOwnerClearance()
                ) {
                    consumedCount.incrementAndGet()
                }
            }.apply { start() }
        }

        assertTrue(ready.await(5, TimeUnit.SECONDS))
        start.countDown()
        workers.forEach { it.join(5_000) }
        assertTrue(workers.none { it.isAlive })
        assertEquals(1, consumedCount.get())
        assertFalse(SharedPreferencesOwnerPauseStore(context).isPausedForOwner())
    }
}
