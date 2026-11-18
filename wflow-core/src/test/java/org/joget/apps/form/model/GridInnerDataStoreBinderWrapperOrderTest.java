package org.joget.apps.form.model;

import java.util.ArrayList;
import java.util.List;
import org.joget.apps.form.service.FileUtil;
import org.joget.apps.form.service.FormUtil;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A grid row copied from a row that is removed in the same edit takes its files during the store. The
 * removed row's files must therefore be deleted after the store, not before, while the removed rows are
 * still worked out from what the grid loaded before the store.
 */
public class GridInnerDataStoreBinderWrapperOrderTest {

    private static FormRow row(String id) {
        FormRow r = new FormRow();
        r.setId(id);
        return r;
    }

    @Test
    public void removedRowFilesAreDeletedAfterTheStore() {
        final List<String> events = new ArrayList<String>();
        Element element = mock(Element.class);
        FormLoadBinder loadBinder = mock(FormLoadBinder.class);
        FormRowSet loaded = new FormRowSet();
        loaded.add(row("removed"));
        loaded.add(row("kept"));
        when(loadBinder.load(any(), any(), any())).thenReturn(loaded);
        when(element.getLoadBinder()).thenReturn(loadBinder);

        FormStoreBinder storeBinder = mock(FormStoreBinder.class);
        when(storeBinder.store(any(), any(), any())).thenAnswer(inv -> {
            events.add("store");
            return inv.getArgument(1);
        });
        GridInnerDataRetriever retriever = mock(GridInnerDataRetriever.class);
        when(retriever.getInnerForm()).thenReturn(mock(Form.class));

        GridInnerDataStoreBinderWrapper wrapper = new GridInnerDataStoreBinderWrapper(retriever, storeBinder) {
            @Override
            public void storeInnerData(FormRowSet rows) {
                // inner form data is not part of this check
            }
        };
        wrapper.setDeleteFiles(true);

        FormRowSet posted = new FormRowSet();
        posted.add(row("kept"));
        posted.add(row("copy-of-removed"));

        try (MockedStatic<FileUtil> fu = Mockito.mockStatic(FileUtil.class);
                MockedStatic<FormUtil> form = Mockito.mockStatic(FormUtil.class, Mockito.CALLS_REAL_METHODS)) {
            form.when(() -> FormUtil.findLoadBinder(any())).thenReturn(null);
            fu.when(() -> FileUtil.deleteFiles(any(Form.class), anyString())).thenAnswer(inv -> {
                events.add("delete " + inv.getArgument(1));
                return null;
            });
            wrapper.store(element, posted, new FormData());
        }

        List<String> expected = new ArrayList<String>();
        expected.add("store");
        expected.add("delete removed");
        assertEquals(expected, events);
    }
}
