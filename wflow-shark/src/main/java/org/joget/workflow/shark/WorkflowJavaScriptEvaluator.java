package org.joget.workflow.shark;

import java.util.Date;
import java.util.Iterator;
import java.util.Map;
import org.enhydra.shark.api.RootException;
import org.enhydra.shark.api.client.wfmc.wapi.WMSessionHandle;
import org.enhydra.shark.api.common.SharkConstants;
import org.enhydra.shark.api.internal.scripting.Evaluator;
import org.enhydra.shark.api.internal.working.CallbackUtilities;
import org.joget.apps.app.service.ScriptSandbox;
import org.joget.workflow.model.WorkflowAssignment;
import org.joget.workflow.model.WorkflowDeadline;
import org.joget.workflow.model.dao.WorkflowHelper;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONObject;
import org.mozilla.javascript.Scriptable;
import org.springframework.context.ApplicationContext;

/**
 * Implementation of the Evaluator interface which evaluates the condition body as a java
 * script expression.
 */
 public class WorkflowJavaScriptEvaluator implements Evaluator {

    private static final String LOG_CHANNEL = "Scripting";
    private CallbackUtilities cus;

    public void configure(CallbackUtilities cus) throws Exception {
        this.cus = cus;
    }

    /**
     * Evaluate the condition using java script as the expression language. This method
     * returns true if the condition is satisfied.
     *
     * @param condition The condition
     * @param context The context
     * @return True if the condition is true
     */
    public boolean evaluateCondition(WMSessionHandle shandle,
            String procId,
            String actId,
            String condition,
            Map context) throws Exception {
        if (condition == null || condition.trim().length() == 0) {
            return true;
        }

        java.lang.Object eval = evaluateExpression(shandle,
                procId,
                actId,
                condition,
                context,
                java.lang.Boolean.class);
        try {
            return ((Boolean) eval).booleanValue();
        } catch (Exception ex) {
            logError(shandle, procId, actId, condition, "The result of condition cannot be converted to boolean.");
            throw ex;
        }

    }

    /**
     * Evaluates the given expression.
     *
     * @param expr The expression String
     * @param context The workflow context
     * @param resultClass Returned object should be the instance of this Java class
     * @return The result of expression evaluation.
     */
    public java.lang.Object evaluateExpression(WMSessionHandle shandle,
            String procId,
            String actId,
            String expr,
            Map context,
            Class resultClass) throws Exception {

        ApplicationContext appContext = WorkflowUtil.getApplicationContext();
        WorkflowHelper workflowMapper = (WorkflowHelper) appContext.getBean("workflowHelper");
            
        WorkflowAssignment ass= null;
        if (procId != null && !procId.isEmpty()) {
            ass = new WorkflowAssignment(); //dummy assignment object for form hash variable
            ass.setActivityId(actId);
            ass.setProcessId(procId);
        }
        expr = workflowMapper.processHashVariable(expr, ass, null, null);
            
        if (context.containsKey(SharkConstants.PROCESS_STARTED_TIME)
                && context.containsKey(SharkConstants.ACTIVITY_ACCEPTED_TIME)
                && context.containsKey(SharkConstants.ACTIVITY_ACTIVATED_TIME)) {
            
            try {
                WorkflowDeadline workflowDeadline = new WorkflowDeadline();
                workflowDeadline.setContext(context);
                workflowDeadline.setDeadlineExpression(expr);

                WorkflowDeadline newDeadline = workflowMapper.executeDeadlinePlugin(procId, actId, workflowDeadline, (Date) context.get(SharkConstants.PROCESS_STARTED_TIME), (Date) context.get(SharkConstants.ACTIVITY_ACCEPTED_TIME), (Date) context.get(SharkConstants.ACTIVITY_ACTIVATED_TIME));

                expr = newDeadline.getDeadlineExpression();
            } catch (Exception e) {
                //ignore
            }
        }

        java.lang.Object eval;
        try {
            eval = evaluate(expr, context, procId, actId, resultClass);

            cus.debug(shandle, LOG_CHANNEL, "JavaScriptEvaluator -> Javascript expression "
                    + expr + " is evaluated to " + eval);
            return eval;

        } catch (Exception ex) {
            logError(shandle, procId, actId, expr, "Result cannot be evaluated");
            if (ex instanceof Exception) {
                throw (Exception) ex;
            }
            throw new RootException("Result cannot be evaluated", ex);
        }
    }

    /**
     * Runs the expression with the process context and the process/activity ids as script variables. Under virtual
     * host it runs in {@link ScriptSandbox}: confined to value types by ScriptClassShutter, on a sandbox worker with
     * the script time limit and memory budget, so a tenant's condition cannot hold the Shark engine thread or use up
     * the shared heap; a condition stopped by a limit fails like any other condition error. Other deployments run it
     * as before.
     */
    static java.lang.Object evaluate(String expr, Map context, String procId, String actId, Class resultClass) throws Exception {
        if (org.joget.commons.util.HostManager.isVirtualHostEnabled()) {
            return ScriptSandbox.runCondition((cx, scope) -> {
                Map values = new java.util.HashMap();
                for (Object o : context.entrySet()) {
                    Map.Entry e = (Map.Entry) o;
                    values.put(e.getKey(), ScriptSandbox.scriptValue(e.getValue()));
                }
                prepareContext(scope, values, procId, actId);
                java.lang.Object result = ScriptSandbox.evaluateString(cx, scope, expr);
                if (resultClass != null) {
                    return org.mozilla.javascript.Context.toType(result, resultClass);
                }
                if (result instanceof org.mozilla.javascript.Wrapper) {
                    result = ((org.mozilla.javascript.Wrapper) result).unwrap();
                }
                return ScriptSandbox.toPlainValue(result);
            });
        }
        org.mozilla.javascript.Context cx = org.mozilla.javascript.Context.enter();
        try {
            Scriptable scope = cx.initStandardObjects(null);
            prepareContext(scope, context, procId, actId);
            if (resultClass != null) {
                return org.mozilla.javascript.Context.toType(cx.evaluateString(scope, expr, "", 1, null), resultClass);
            }
            return cx.evaluateString(scope, expr, "", 1, null);
        } finally {
            org.mozilla.javascript.Context.exit();
        }
    }

    private static void prepareContext(Scriptable scope, Map context, String procId, String actId)
            throws Exception {
        Iterator iter = context.entrySet().iterator();
        while (iter.hasNext()) {
            Map.Entry me = (Map.Entry) iter.next();
            String key = me.getKey().toString();
            java.lang.Object value = me.getValue();
            // System.err.println("Value for key "+key+" is "+value+", class is
            // "+value.getClass().getName());
            scope.put(key, scope, value);
        }
        if (procId != null) {
            scope.put(SharkConstants.PROC_KEY, scope, procId);
        }
        if (actId != null) {
            scope.put(SharkConstants.ACT_KEY, scope, actId);
        }
    }
    
    private void logError(WMSessionHandle shandle, String proId, String actId, String expr, String message) {
        JSONObject jObj = new JSONObject();
        jObj.put("proId", proId);
        jObj.put("actId", actId);
        jObj.put("expr", expr);
        jObj.put("m", message);
        cus.error(shandle, LOG_CHANNEL, jObj.toString());
    }
}
