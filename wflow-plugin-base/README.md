# Plugin lookup

`PluginManager.getPlugin` checks OSGi plugins before classpath plugins. The OSGi missing-class cache
records names for which no OSGi class was found. A multitenant security weave that returns `null`
is not added to this cache by `PluginManager`; the multitenant manager decides. It caches a failure
that no caller can change (a `final` plugin class, an unresolved import), and leaves a security
refusal uncached so that a later lookup can retry. Either way the lookup returns no plugin.

The missing-class cache and the resolved-class cache keep their existing tenant scope and cache
invalidation behavior. Actual missing classes remain negatively cached.
