package org.enhydra.shark;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.enhydra.shark.api.internal.instancepersistence.DeadlinePersistenceObject;
import org.joget.workflow.shark.model.CustomActivityPersistenceObject;
import org.joget.workflow.shark.model.CustomDeadlinePersistenceObject;
import org.junit.jupiter.api.Test;

/**
 * reevaluateDeadlines pairs an activity's deadlines with its deadline definitions by position, so they must be in
 * creation (counter) order even when the counters have different numbers of digits.
 */
public class DeadlineCreationOrderTest {

    @Test
    public void ordersByCounterAcrossDigitCounts() {
        List<CustomDeadlinePersistenceObject> ordered = CustomWfActivityImpl.deadlinesInCreationOrder(
                deadlines(10, 9, 100, 8));

        assertEquals(Arrays.asList("8", "9", "10", "100"), uniqueIds(ordered));
    }

    @Test
    public void keepsCreationOrderThatIsAlreadyNumeric() {
        List<CustomDeadlinePersistenceObject> ordered = CustomWfActivityImpl.deadlinesInCreationOrder(
                deadlines(1001424, 1001425));

        assertEquals(Arrays.asList("1001424", "1001425"), uniqueIds(ordered));
    }

    @Test
    public void sharkDeadlineComparatorPutsTenBeforeNine() {
        // Shark's own DeadlineComparator, which checkDeadlines used before: the unique id compared as text.
        List<DeadlinePersistenceObject> byText = new ArrayList<DeadlinePersistenceObject>();
        for (CustomDeadlinePersistenceObject d : deadlines(9, 10)) {
            byText.add(d.getDeadlinePersistenceObject());
        }
        Collections.sort(byText, new WfActivityImpl.DeadlineComparator());

        assertEquals(Arrays.asList("10", "9"), Arrays.asList(byText.get(0).getUniqueId(), byText.get(1).getUniqueId()));
        assertEquals(Arrays.asList("9", "10"), uniqueIds(CustomWfActivityImpl.deadlinesInCreationOrder(deadlines(9, 10))));
    }

    @Test
    public void doesNotChangeTheActivityDeadlineCollection() {
        List<CustomDeadlinePersistenceObject> original = deadlines(10, 9);

        CustomWfActivityImpl.deadlinesInCreationOrder(original);

        assertEquals(Arrays.asList("10", "9"), uniqueIds(original));
    }

    private static List<CustomDeadlinePersistenceObject> deadlines(long... counters) {
        CustomActivityPersistenceObject activity = new CustomActivityPersistenceObject();
        activity.setId("1_1_proc_act");
        activity.setProcessId("1_proc");
        List<CustomDeadlinePersistenceObject> list = new ArrayList<CustomDeadlinePersistenceObject>();
        for (long cnt : counters) {
            CustomDeadlinePersistenceObject d = new CustomDeadlinePersistenceObject();
            d.setCnt(cnt);
            d.setActivity(activity);
            d.setExceptionName("e" + cnt);
            list.add(d);
        }
        return list;
    }

    private static List<String> uniqueIds(List<CustomDeadlinePersistenceObject> deadlines) {
        List<String> ids = new ArrayList<String>();
        for (CustomDeadlinePersistenceObject d : deadlines) {
            ids.add(d.getDeadlinePersistenceObject().getUniqueId());
        }
        return ids;
    }
}
