package dev.tinyflow.core.test;

import dev.tinyflow.core.chain.Chain;
import dev.tinyflow.core.chain.ChainDefinition;
import dev.tinyflow.core.util.JsCodeException;
import dev.tinyflow.core.util.JsConditionUtil;
import dev.tinyflow.core.chain.repository.LocalChainLock;
import dev.tinyflow.core.chain.repository.InMemoryChainStateRepository;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

/** 验证 JavaScript 条件转换、上下文变量传递和本地实例锁行为。 */
public class ScriptAndLockTest {

    @Test
    public void evaluatesBooleanAndNumericJavaScriptResults() {
        Chain chain = new Chain(new ChainDefinition(), "script-state");
        chain.setChainStateRepository(new InMemoryChainStateRepository());
        Map<String, Object> variables = new HashMap<String, Object>();
        variables.put("count", 3);
        assertTrue(JsConditionUtil.eval("count > 2", chain, variables));
        assertFalse(JsConditionUtil.eval("count < 2", chain, variables));
        assertEquals(7L, JsConditionUtil.evalLong("count + 4", chain, variables));
        assertEquals(1L, JsConditionUtil.evalLong("1.75", chain, variables));
    }

    @Test(expected = JsCodeException.class)
    public void invalidJavaScriptIsReportedAsDomainException() {
        Chain chain = new Chain(new ChainDefinition(), "script-state-invalid");
        chain.setChainStateRepository(new InMemoryChainStateRepository());
        JsConditionUtil.eval("this is not valid javascript", chain, null);
    }

    @Test
    public void localLockSerializesSameInstanceAndReleasesAfterClose() throws Exception {
        LocalChainLock first = new LocalChainLock("lock-state", 0, TimeUnit.MILLISECONDS);
        assertTrue(first.isAcquired());
        final AtomicBoolean blocked = new AtomicBoolean(true);
        final CountDownLatch attempted = new CountDownLatch(1);
        Thread contender = new Thread(new Runnable() {
            @Override
            public void run() {
                LocalChainLock lock = new LocalChainLock("lock-state", 20, TimeUnit.MILLISECONDS);
                blocked.set(lock.isAcquired());
                lock.close();
                attempted.countDown();
            }
        });
        contender.start();
        assertTrue(attempted.await(1, TimeUnit.SECONDS));
        assertFalse(blocked.get());
        first.close();

        LocalChainLock next = new LocalChainLock("lock-state", 100, TimeUnit.MILLISECONDS);
        try {
            assertTrue(next.isAcquired());
        } finally {
            next.close();
        }
    }

    @Test(expected = IllegalArgumentException.class)
    public void localLockRejectsBlankInstanceId() {
        new LocalChainLock("", 1, TimeUnit.MILLISECONDS);
    }

    @Test(expected = IllegalArgumentException.class)
    public void localLockRejectsWhitespaceInstanceId() {
        new LocalChainLock("   ", 1, TimeUnit.MILLISECONDS);
    }
}
