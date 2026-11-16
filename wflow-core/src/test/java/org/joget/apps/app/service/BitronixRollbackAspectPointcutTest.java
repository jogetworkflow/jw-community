package org.joget.apps.app.service;

import java.lang.reflect.Method;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.weaver.tools.PointcutExpression;
import org.aspectj.weaver.tools.PointcutParameter;
import org.aspectj.weaver.tools.PointcutParser;
import org.aspectj.weaver.tools.ShadowMatch;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link BitronixRollbackAspect#captureRollbackCause} must match the
 * {@code TransactionAspectSupport.completeTransactionAfterThrowing} of the Spring version on the
 * classpath. Spring 7 added a parameter between the {@code TransactionInfo} and the
 * {@code Throwable}, so the pointcut binds the first and the last argument. Checked with AspectJ's
 * own matcher, without weaving.
 */
public class BitronixRollbackAspectPointcutTest {

    private static final String EXECUTION =
            "execution(* org.springframework.transaction.interceptor.TransactionAspectSupport.completeTransactionAfterThrowing(..))";

    @Test
    public void pointcutMatchesCompleteTransactionAfterThrowing() throws Exception {
        String pointcut = BitronixRollbackAspect.class
                .getDeclaredMethod("captureRollbackCause", ProceedingJoinPoint.class, Object.class, Throwable.class)
                .getAnnotation(Around.class).value();

        ShadowMatch match = match(pointcut);

        assertTrue(match.alwaysMatches(), pointcut + " must match " + completeTransactionAfterThrowing());
    }

    @Test
    public void spring6FormNeverMatches() throws Exception {
        // negative control: the form used before Spring 7, which this test must be able to tell apart
        ShadowMatch match = match(EXECUTION + " && args(txInfo, ex)");

        assertTrue(match.neverMatches());
    }

    private static ShadowMatch match(String pointcut) throws Exception {
        ClassLoader loader = BitronixRollbackAspectPointcutTest.class.getClassLoader();
        PointcutParser parser = PointcutParser.getPointcutParserSupportingAllPrimitivesAndUsingSpecifiedClassloaderForResolution(loader);
        PointcutParameter[] parameters = {
            parser.createPointcutParameter("txInfo", Object.class),
            parser.createPointcutParameter("ex", Throwable.class)
        };
        PointcutExpression expression = parser.parsePointcutExpression(pointcut, BitronixRollbackAspect.class, parameters);
        return expression.matchesMethodExecution(completeTransactionAfterThrowing());
    }

    /** The one declared method, with the first and last parameters the advice binds. */
    private static Method completeTransactionAfterThrowing() {
        Method target = null;
        int found = 0;
        for (Method m : TransactionAspectSupport.class.getDeclaredMethods()) {
            if (m.getName().equals("completeTransactionAfterThrowing")) {
                target = m;
                found++;
            }
        }
        assertEquals(1, found, "declared completeTransactionAfterThrowing methods");
        assertNotNull(target);
        Class<?>[] types = target.getParameterTypes();
        // TransactionInfo is a protected nested class, so it is compared by name
        assertEquals(TransactionAspectSupport.class.getName() + "$TransactionInfo", types[0].getName());
        assertEquals(Throwable.class, types[types.length - 1]);
        return target;
    }
}
