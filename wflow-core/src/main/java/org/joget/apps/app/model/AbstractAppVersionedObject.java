package org.joget.apps.app.model;

import java.io.Serializable;
import java.util.Date;
import org.hibernate.StatelessSession;
import org.hibernate.proxy.HibernateProxy;
import org.hibernate.proxy.LazyInitializer;
import org.simpleframework.xml.Element;
import org.springmodules.validation.bean.conf.loader.annotation.handler.RegExp;

/**
 * Abstract class to represent an object that is under app versioned.
 */
public class AbstractAppVersionedObject implements Serializable {

    public static final String ID_SEPARATOR = "_";
    private transient AppDefinition appDefinition;
    @Element(required = false)
    @RegExp(value = "^[ \\.0-9a-zA-Z_-]+$")
    private String id;
    @Element(required = false)
    private String appId;
    @Element(required = false)
    private Long appVersion;

    private String name;
    private String description;
    private String json;
    private Date dateCreated;
    private Date dateModified;

    public AppDefinition getAppDefinition() {
        return releaseFromStatelessSession(appDefinition);
    }

    /**
     * Hibernate initializes a lazy collection of a detached entity through a temporary
     * StatelessSession, and the proxies it creates while doing so stay bound to that
     * session. A StatelessSession refuses to initialize a proxy ("proxies cannot be
     * fetched by a stateless session"), so such a proxy is unusable for the rest of its
     * life. Detach it from that session so the usual out-of-session initialization
     * applies instead.
     *
     * @param appDefinition the possibly proxied app definition
     * @return the same reference
     */
    static AppDefinition releaseFromStatelessSession(AppDefinition appDefinition) {
        if (appDefinition instanceof HibernateProxy proxy) {
            LazyInitializer initializer = proxy.getHibernateLazyInitializer();
            if (initializer.isUninitialized() && initializer.getSession() instanceof StatelessSession) {
                initializer.unsetSession();
            }
        }
        return appDefinition;
    }

    public void setAppDefinition(AppDefinition appDefinition) {
        this.appDefinition = appDefinition;
    }

    public String getAppId() {
        AppDefinition appDef = getAppDefinition();
        if (appDef != null) {
            return appDef.getId();
        } else {
            return appId;
        }
    }

    public void setAppId(String appId) {
        this.appId = appId;
    }

    public Long getAppVersion() {
        AppDefinition appDef = getAppDefinition();
        if (appDef != null) {
            return appDef.getVersion();
        } else {
            return appVersion;
        }
    }

    public void setAppVersion(Long appVersion) {
        this.appVersion = appVersion;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getName() {
        return (name == null)?"":name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getJson() {
        return json;
    }

    public void setJson(String json) {
        this.json = json;
    }

    public Date getDateCreated() {
        return dateCreated;
    }

    public void setDateCreated(Date dateCreated) {
        this.dateCreated = dateCreated;
    }

    public Date getDateModified() {
        return dateModified;
    }

    public void setDateModified(Date dateModified) {
        this.dateModified = dateModified;
    }

    @Override
    public String toString() {
        return "{" + "id:\"" + id + "\", appId:\"" + getAppId() + "\", appVersion:\"" + getAppVersion() + "\", name:\"" + getName() + "\", dateCreated:\"" + getDateCreated() + "\", dateModified:\"" + getDateModified() + "\"}";
    }
}
