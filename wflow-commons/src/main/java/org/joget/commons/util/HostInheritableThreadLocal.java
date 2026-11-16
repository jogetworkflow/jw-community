package org.joget.commons.util;

public final class HostInheritableThreadLocal<T> extends InheritableThreadLocal<T> {
    
    @Override
    public void set(T value) {
        SecurityManager sm = SecurityManagerLocator.current();
        if (sm != null) {
            sm.checkPermission(new HostPermission("HostInheritableThreadLocal"));
        }
        
        super.set(value);
    }
    
    @Override
    public void remove() {
        SecurityManager sm = SecurityManagerLocator.current();
        if (sm != null) {
            sm.checkPermission(new HostPermission("HostInheritableThreadLocal"));
        }
        
        super.remove();
    }
}
