package org.joget.apps.app.controller;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.client.HttpClients;
import org.joget.apps.app.dao.AppDefinitionDao;
import org.joget.apps.app.model.AppDefinition;
import org.joget.apps.app.service.AppService;
import org.joget.apps.app.web.RequestOriginUtil;
import org.joget.apps.app.service.AppUtil;
import org.joget.apps.app.service.MarketplaceUtil;
import org.joget.commons.spring.model.Setting;
import org.joget.commons.util.LogUtil;
import org.joget.commons.util.ResourceBundleUtil;
import org.joget.commons.util.SecurityUtil;
import org.joget.commons.util.SetupManager;
import org.joget.commons.util.TrustedDownloadUtil;
import org.joget.plugin.base.PluginManager;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.ui.ModelMap;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
@Lazy
public class MarketplaceController {
    
    @Autowired
    AppService appService;
    
    @Autowired
    SetupManager setupManager;
    
    @Autowired
    private PluginManager pluginManager;
    
    @Autowired
    private AppDefinitionDao appDefinitionDao;
    
    @RequestMapping({"/desktop/marketplace/app"})
    public String marketplaceApp(ModelMap model, @RequestParam(value = "url") String url) {
        url = url.trim();
        boolean trusted = validateTrustedUrl(url);

        if (trusted) {
            model.addAttribute("appUrl", url);
        } else {
            model.addAttribute("appUrl", "");
        }
        
        return "desktop/marketplaceApp";
    }
    
    @RequestMapping(value = "/json/marketplace/list", method = RequestMethod.GET)
    public void marketplaceList(HttpServletResponse response, Writer writer, @RequestParam(value = "callback", required = false) String callback, 
            @RequestParam(value = "search", required = false) String search, @RequestParam(value = "type", required = false) String type, 
            @RequestParam(value = "category", required = false) String category, @RequestParam(value = "isNew", required = false) Boolean isNew,
            @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws JSONException, IOException {
        AppUtil.writeJson(writer, MarketplaceUtil.getList(search, type, category, isNew, sort, desc, start, rows), callback);
    }
    
    @RequestMapping(value = "/json/marketplace/template/config", method = RequestMethod.GET)
    public void marketplaceTemplateConfig(HttpServletResponse response, Writer writer, @RequestParam(value = "id") String id) throws JSONException, IOException {
        AppUtil.writeJson(writer, MarketplaceUtil.getTemplateConfig(id), null);
    }
    
    @RequestMapping(value = "/json/apps/verify", method = RequestMethod.HEAD)
    public void verifyUrl(Writer writer, HttpServletRequest request, HttpServletResponse response, @RequestParam("url") String url) throws IOException {
        url = url.trim();
        boolean trusted = validateTrustedUrl(url);
        if (!trusted) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "Untrusted URL");
            return;
        }
        
        // Redirects are followed manually and every hop is re-validated against the trusted hosts,
        // so a trusted host cannot hand the fetch to an arbitrary host.
        CloseableHttpClient client = HttpClients.custom().disableRedirectHandling().build();
        try (CloseableHttpResponse httpResponse = TrustedDownloadUtil.execute(client, "HEAD", url, getTrustedUrls(), null)) {
            response.setStatus(httpResponse.getStatusLine().getStatusCode());
        } catch (TrustedDownloadUtil.UntrustedRedirectException e) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "Untrusted URL");
        } finally {
            client.close();
        }
    }
    
    @RequestMapping(value = "/json/apps/install", method = RequestMethod.POST)
    public void installMarketplaceApp(Writer writer, HttpServletRequest request, HttpServletResponse response, @RequestParam(value = "callback", required = false) String callback, @RequestParam("url") String url) throws IOException, JSONException {
        JSONObject jsonObject = new JSONObject();

        // installing a plugin or app is state-changing and "/web/json/*" is excluded from CSRFGuard,
        // so require the token that ConnectionManager.post sends with every console call, or a
        // same-origin POST: plugins (e.g. the AI Agent Builder) install with a bare same-origin
        // $.post that carries no token, and a cross-site page cannot forge its Origin or Referer
        if (!SecurityUtil.validateCsrfToken(request) && !RequestOriginUtil.isSameOriginRequest(request)) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }

        // validate trusted URL; the trimmed value is the one validated and fetched
        url = url.trim();
        boolean trusted = validateTrustedUrl(url);
        if (!trusted) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN, "Untrusted URL");
            return;
        }

        // get URL InputStream. Redirects are followed manually: every hop is re-validated against the
        // trusted hosts before it is requested, so the stored marketplace credentials below are only
        // ever sent to a trusted URL.
        HttpClientBuilder builder = HttpClients.custom().disableRedirectHandling();
        CloseableHttpClient client = builder.build();
        InputStream in = null;
        CloseableHttpResponse httpResponse = null;
        try {
            //authentication
            Map<String, String> requestHeaders = new HashMap<String, String>();
            String marketplaceAuth = setupManager.getSettingValue("marketplaceAuth");
            if (marketplaceAuth != null && !marketplaceAuth.isEmpty()) {
                requestHeaders.put("Authorization", "Basic " + SecurityUtil.decrypt(marketplaceAuth));
            }

            try {
                httpResponse = TrustedDownloadUtil.execute(client, "GET", url, getTrustedUrls(), requestHeaders);
            } catch (TrustedDownloadUtil.UntrustedRedirectException e) {
                response.sendError(HttpServletResponse.SC_FORBIDDEN, "Untrusted URL");
                return;
            }
            HttpEntity entity = httpResponse.getEntity();
            in = (entity != null) ? entity.getContent() : null;

            if (in != null && httpResponse.getStatusLine().getStatusCode() == HttpServletResponse.SC_OK) {
                String filename = "";
                //get all headers
                Header[] headers = httpResponse.getAllHeaders();
                for (Header header : headers) {
                    if ("Content-Disposition".equalsIgnoreCase(header.getName())) {
                        filename = extractContentDispositionFilename(header.getValue());
                        break;
                    }
                }

                if (filename.endsWith(".jar")) {
                    pluginManager.upload(filename, in);
                    jsonObject.accumulate("pluginName", filename);
                } else {
                    // read InputStream
                    byte[] fileContent = readInputStream(in);

                    // import app
                    final AppDefinition appDef = appService.importApp(fileContent);
                    if (appDef != null) {
                        TransactionTemplate transactionTemplate = (TransactionTemplate)AppUtil.getApplicationContext().getBean("transactionTemplate");
                        transactionTemplate.execute(new TransactionCallback<Object>() {
                            public Object doInTransaction(TransactionStatus ts) {
                                appService.publishApp(appDef.getId(), null);
                                return false;
                            }
                        });
                        jsonObject.accumulate("appId", appDef.getAppId());
                        jsonObject.accumulate("appName", appDef.getName());
                        jsonObject.accumulate("appVersion", appDef.getVersion());
                    }
                }
            }
        } finally {
            try {
                if (in != null) { // Check if 'in' is not null before closing
                    in.close();
                }
            } catch(IOException e) {
            }
            try {
                if (httpResponse != null) {
                    httpResponse.close();
                }
            } catch(IOException e) {
            }
            try {
                client.close();
            } catch(IOException e) {
            }
        }

        AppUtil.writeJson(writer, jsonObject, callback);
    }
    
    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/marketplace", method = RequestMethod.POST)
    public String consoleAppMarketplace(ModelMap model, @RequestParam(value = "type") String type, @RequestParam(value = "pluginType") String pluginType, 
            @RequestParam(value = "username", required = false) String username, @RequestParam(value = "password", required = false) String password, 
            @RequestParam(value = "login", required = false) Boolean login) {
        
        if ("app".equals(type)) {
            type = "platform";
        }
        
        model.addAttribute("type", type);
        model.addAttribute("pluginType", pluginType);
        
        if (username != null && "_ContinueAsGuest".endsWith(username)) {
            Setting marketplaceAuth = new Setting();
            marketplaceAuth.setProperty("marketplaceAuth");
            marketplaceAuth.setValue("");
            model.addAttribute("isAnonymous", "true");

            setupManager.saveSetting(marketplaceAuth);
        } else if (username != null && password != null) {
            //validate login
            if (!MarketplaceUtil.login(username, password)) {
                model.addAttribute("error", "true");
                return "console/apps/marketplaceLogin";
            }
        } else {
            //authentication header not exist, require login
            String marketplaceAuth = setupManager.getSettingValue("marketplaceAuth");
            if ((login != null && login) || marketplaceAuth == null) {
                return "console/apps/marketplaceLogin";
            }
            
            if (marketplaceAuth.isEmpty()) {
                model.addAttribute("isAnonymous", "true");
            }
        }
        
        return "console/apps/marketplace";
    }
    
    @RequestMapping(value = "/json/marketplace/plugin/listCategory", method = RequestMethod.GET)
    public void getPluginCategories(Writer writer, @RequestParam(value = "component", required = false) String component, @RequestParam(value = "callback", required = false) String callback, HttpServletRequest request) throws JSONException, IOException {
        JSONObject jsonObject = MarketplaceUtil.listCategories(component);
        AppUtil.writeJson(writer, jsonObject, callback);
    }
    
    //get plugin and plugin categories by calling marketplace api
    @RequestMapping(value = "/json/marketplace/plugin/list", method = RequestMethod.GET)
    public void getPlugins(Writer writer, @RequestParam(value = "search", required = false) String search, @RequestParam(value = "classes", required = false) String classes, @RequestParam(value = "categories", required = false) String categories, @RequestParam(value = "callback", required = false) String callback, HttpServletRequest request) throws JSONException, IOException {
        List<String> classesList = new ArrayList<String>();
        if (classes != null && !classes.isEmpty()) {
            classesList.addAll(Arrays.asList(classes.split(";")));
        }
        
        List<String> categoriesList = new ArrayList<String>();
        if (categories != null && !categories.isEmpty()) {
            categoriesList.addAll(Arrays.asList(categories.split(";")));
        }
        
        JSONObject jsonObject = MarketplaceUtil.listPlugins(search, categoriesList, classesList);
        
        AppUtil.writeJson(writer, jsonObject, callback);
    }
    
    /**
     * Reads a specified InputStream, returning its contents in a byte array
     * @param in
     * @return
     * @throws IOException 
     */
    protected byte[] readInputStream(InputStream in) throws IOException {
        byte[] fileContent;
        ByteArrayOutputStream out = null;
        try {
            out = new ByteArrayOutputStream();
            BufferedInputStream bin = new BufferedInputStream(in);
            int len;
            byte[] buffer = new byte[4096];
            while ((len = bin.read(buffer)) > 0) {
                out.write(buffer, 0, len);
            }
            out.flush();
            fileContent = out.toByteArray();
            return fileContent;
        } finally {
            try {
                if (out != null) {
                    out.close();
                }
                if (in != null) {
                    in.close();
                }
            } catch (IOException ex) {
                LogUtil.error(getClass().getName(), ex, ex.getMessage());
            }
        }
    }    
    
    /**
     * Extracts the {@code filename=} value from a {@code Content-Disposition} header, stripping
     * surrounding quotes and trailing parameters; see
     * {@link TrustedDownloadUtil#extractContentDispositionFilename(String)}.
     */
    protected static String extractContentDispositionFilename(String headerValue) {
        return TrustedDownloadUtil.extractContentDispositionFilename(headerValue);
    }

    /**
     * Validates a caller-supplied URL against the configured trusted marketplace hosts
     * ({@code appCenter.link.marketplace.trusted}). The check is a strict per-URI host/scheme/port
     * match via {@link SecurityUtil#isTrustedDownloadUrl(String, String)}, not a string prefix, so
     * a suffix host ({@code marketplace.joget.org.evil.example}), an {@code @userinfo} authority
     * ({@code marketplace.joget.org@evil.example}) or an added port no longer passes.
     */
    protected boolean validateTrustedUrl(String url) {
        return SecurityUtil.isTrustedDownloadUrl(url, getTrustedUrls());
    }

    /**
     * The configured trusted marketplace base URLs ({@code appCenter.link.marketplace.trusted}).
     */
    protected String getTrustedUrls() {
        return ResourceBundleUtil.getMessage("appCenter.link.marketplace.trusted");
    }
}
