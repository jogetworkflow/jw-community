package org.joget.apps.app.controller;

import au.com.bytecode.opencsv.CSVWriter;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.apache.commons.codec.binary.Base64;
import org.apache.commons.collections.map.ListOrderedMap;
import org.apache.commons.io.FileUtils;
import org.apache.commons.lang.StringEscapeUtils;
import org.apache.commons.lang.StringUtils;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.merge.MergeStrategy;
import org.joget.apps.app.dao.*;
import org.joget.apps.app.model.*;
import org.joget.apps.app.service.*;
import org.joget.apps.app.web.LocalLocaleResolver;
import org.joget.apps.datalist.service.DataListService;
import org.joget.apps.datalist.service.JsonUtil;
import org.joget.apps.ext.ConsoleWebPlugin;
import org.joget.apps.form.dao.FormDataDao;
import org.joget.apps.form.lib.DefaultFormBinder;
import org.joget.apps.form.model.Form;
import org.joget.apps.form.model.FormBinder;
import org.joget.apps.form.model.FormERDEntityRetriever;
import org.joget.apps.form.service.CustomFormDataTableUtil;
import org.joget.apps.form.service.FormService;
import org.joget.apps.form.service.FormUtil;
import org.joget.apps.generator.service.GeneratorUtil;
import org.joget.apps.userview.service.UserviewService;
import org.joget.apps.workflow.security.EnhancedWorkflowUserManager;
import org.joget.commons.spring.model.ResourceBundleMessage;
import org.joget.commons.spring.model.ResourceBundleMessageDao;
import org.joget.commons.spring.model.Setting;
import org.joget.commons.util.*;
import org.joget.directory.dao.*;
import org.joget.directory.model.*;
import org.joget.directory.model.service.*;
import org.joget.logs.LogViewerAppender;
import org.joget.plugin.base.Plugin;
import org.joget.plugin.base.PluginException;
import org.joget.plugin.base.PluginManager;
import org.joget.plugin.property.model.PropertyEditable;
import org.joget.plugin.property.service.PropertyUtil;
import org.joget.workflow.model.WorkflowActivity;
import org.joget.workflow.model.WorkflowProcess;
import org.joget.workflow.model.WorkflowProcessLink;
import org.joget.workflow.model.WorkflowVariable;
import org.joget.workflow.model.dao.WorkflowAssignmentDao;
import org.joget.workflow.model.service.WorkflowManager;
import org.joget.workflow.model.service.WorkflowUserManager;
import org.joget.workflow.util.WorkflowUtil;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Controller;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.ui.ModelMap;
import org.springframework.util.ClassUtils;
import org.springframework.validation.BindingResult;
import org.springframework.validation.Validator;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.util.HtmlUtils;

import jakarta.annotation.Resource;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLConnection;
import java.net.URLEncoder;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.*;
import org.apache.http.HttpStatus;
import org.eclipse.jgit.api.errors.GitAPIException;

import static org.joget.apps.app.controller.UserviewWebController.isBackendLicense;
import static org.joget.apps.app.service.AppDevUtil.*;
import org.joget.apps.app.web.GitRequestFilter;
import org.joget.plugin.base.SystemConfigurablePlugin;
import org.springframework.context.annotation.Lazy;

@Controller
@Lazy
public class ConsoleWebController {

    public static final String APP_ZIP_PREFIX = "APP_";
    @Autowired
    UserDao userDao;
    @Autowired
    OrganizationDao organizationDao;
    @Autowired
    DepartmentDao departmentDao;
    @Autowired
    GradeDao gradeDao;
    @Autowired
    GroupDao groupDao;
    @Autowired
    RoleDao roleDao;
    @Autowired
    EmploymentDao employmentDao;
    @Autowired
    WorkflowManager workflowManager;
    @Autowired
    WorkflowUserManager workflowUserManager;
    @Autowired
    SessionInvalidationService sessionInvalidationService;
    @Autowired
    PluginManager pluginManager;
    @Autowired
    @Qualifier("main")
    ExtDirectoryManager directoryManager;
    @Autowired
    ResourceBundleMessageDao rbmDao;
    @Autowired
    Validator validator;
    @Autowired
    AppService appService;
    @Autowired
    UserviewService userviewService;
    @Autowired
    FormService formService;
    @Autowired
    DataListService dataListService;
    @Autowired
    SetupManager setupManager;
    @Resource
    AppDefinitionDao appDefinitionDao;
    @Resource
    FormDefinitionDao formDefinitionDao;
    @Resource
    PackageDefinitionDao packageDefinitionDao;
    @Resource
    MessageDao messageDao;
    @Resource
    EnvironmentVariableDao environmentVariableDao;
    @Resource
    PluginDefaultPropertiesDao pluginDefaultPropertiesDao;
    @Resource
    AppResourceDao appResourceDao;
    @Resource
    UserviewDefinitionDao userviewDefinitionDao;
    @Resource
    DatalistDefinitionDao datalistDefinitionDao;
    @Resource
    BuilderDefinitionDao builderDefinitionDao;
    @Resource
    FormDataDao formDataDao;
    @Autowired
    LocaleResolver localeResolver;
    @Autowired
    UserMetaDataDao userMetaDataDao;
    @Autowired
    AuditTrailManager auditTrailManager;
    @Autowired
    WorkflowAssignmentDao workflowAssignmentDao;

    @RequestMapping({"/index", "/", "/home"})
    public String index(HttpServletRequest request) {
        return "redirect:" + landingPageTarget(WorkflowUtil.getSystemSetupValue("landingPage"), request);
    }

    /**
     * Returns where the index page sends the browser for the given Landing Page, logging values that would redirect to the index page
     * itself (at most once a day per profile and value).
     */
    String landingPageTarget(String landingPage, HttpServletRequest request) {
        String contextPath = request.getContextPath();
        String serverName = request.getServerName();
        // the login page bounces on the session check, the mobile pages on the current user
        boolean loggedIn = !workflowUserManager.isCurrentUserAnonymous() || LoginWebController.isAuthenticatedSession(request);
        String target = LandingPageResolver.resolve(landingPage, contextPath, serverName, loggedIn);
        // the logged-in-only fallback (login and mobile pages) is a supported setting, so only a value that can never work is logged
        if (LandingPageResolver.isSelfRedirecting(landingPage, contextPath, serverName)) {
            String profile = HostManager.getCurrentProfile();
            String key = (profile != null ? profile : "") + "\n" + landingPage;
            if (LandingPageResolver.shouldWarn(key, System.currentTimeMillis())) {
                LogUtil.warn(ConsoleWebController.class.getName(), "Landing Page \"" + landingPage.replaceAll("[\\r\\n]", "") + "\" leads back to the index page and would cause an endless redirect, so " + LandingPageResolver.DEFAULT_LANDING_PAGE + " is used instead. Change it in Settings > General Settings."
                        + (HostManager.isVirtualHostEnabled() ? " (profile " + profile + ")" : ""));
            }
        }
        return target;
    }

    @RequestMapping({"/console", "/console/home"})
    public String consoleHome() {
        return "console/home";
    }
    
    @RequestMapping("/offline")
    public String offline() {
        return "console/offline";
    }

    @RequestMapping("/help/guide")
    public void consoleHelpGuide(Writer writer, @RequestParam("key") String key, @RequestParam(value = "locale", required = false) String localeCode) throws IOException {
        if (key != null && !key.trim().isEmpty()) {
            if (localeCode != null && !localeCode.isEmpty()) {
                // Validate the user-supplied locale the same way as the locale
                // resolver so a malformed value cannot reach the locale-derived
                // sinks; ignore it (keep the current locale) when it is invalid.
                Locale locale = LocalLocaleResolver.parseLocale(localeCode);
                if (locale != null) {
                    LocaleContextHolder.setLocale(locale);
                }
            }
            String message = ResourceBundleUtil.getMessage(key);
            if (message != null && !message.trim().isEmpty()) {
                message = pluginManager.processPluginTranslation(message, getClass().getName(), "console");
                writer.write(message);
            }
        }
    }

    @RequestMapping("/console/directory/orgs")
    public String consoleOrgList(ModelMap model) {
        model.addAttribute("isCustomDirectoryManager", DirectoryUtil.isCustomDirectoryManager());
        return "console/directory/orgList";
    }

    @RequestMapping("/console/directory/org/create")
    public String consoleOrgCreate(ModelMap model) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("organization", new Organization());
        return "console/directory/orgCreate";
    }

    @RequestMapping("/console/directory/org/view/(*:id)")
    public String consoleOrgView(ModelMap model, @RequestParam("id") String id) {
        model.addAttribute("organization", directoryManager.getOrganization(id));
        Collection<Department> departments = directoryManager.getDepartmentsByOrganizationId(null, id, "name", false, null, null);
        Collection<Grade> grades = directoryManager.getGradesByOrganizationId(null, id, "name", false, null, null);
        model.addAttribute("departments", departments);
        model.addAttribute("grades", grades);
        model.addAttribute("isCustomDirectoryManager", DirectoryUtil.isCustomDirectoryManager());
        
        try{
            model.addAttribute("orgId", URLEncoder.encode(id, "UTF-8"));
        } catch (Exception e) {
        }
        return "console/directory/orgView";
    }

    @RequestMapping("/console/directory/org/edit/(*:id)")
    public String consoleOrgEdit(ModelMap model, @RequestParam("id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("organization", organizationDao.getOrganization(id));
        return "console/directory/orgEdit";
    }

    @RequestMapping(value = "/console/directory/org/submit/(*:action)", method = RequestMethod.POST)
    public String consoleOrgSubmit(ModelMap model, @RequestParam("action") String action, @ModelAttribute("organization") Organization organization, BindingResult result) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }

        // validate ID
        validator.validate(organization, result);

        boolean invalid = result.hasErrors();
        if (!invalid) {
            // check error
            Collection<String> errors = new ArrayList<String>();

            if ("create".equals(action)) {
                // check id exist
                if (organizationDao.getOrganization(organization.getId()) != null) {
                    errors.add("console.directory.org.error.label.idExists");
                } else {
                    invalid = !organizationDao.addOrganization(organization);
                }
            } else {
                Organization o = organizationDao.getOrganization(organization.getId());
                o.setName(organization.getName());
                o.setDescription(organization.getDescription());
                invalid = !organizationDao.updateOrganization(o);
            }

            if (!errors.isEmpty()) {
                model.addAttribute("errors", errors);
                invalid = true;
            }
        }

        if (invalid) {
            model.addAttribute("organization", organization);
            if ("create".equals(action)) {
                return "console/directory/orgCreate";
            } else {
                return "console/directory/orgEdit";
            }
        } else {
            String id = organization.getId();
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath + "/web/console/directory/org/view/" + StringEscapeUtils.escapeHtml(id);
            model.addAttribute("url", url);
            return "console/dialogClose";
        }
    }

    @RequestMapping(value = "/console/directory/org/delete", method = RequestMethod.POST)
    public String consoleOrgDelete(@RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String organizationId = (String) strToken.nextElement();
            organizationDao.deleteOrganization(organizationId);
        }
        return "console/directory/orgList";
    }

    @RequestMapping("/console/directory/org/(*:id)/user/assign/view")
    public String consoleOrgUserAssign(ModelMap model, @RequestParam(value = "id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("id", id);
        return "console/directory/orgUserAssign";
    }

    @RequestMapping(value = "/console/directory/org/(*:id)/user/assign/submit", method = RequestMethod.POST)
    public String consoleOrgUserAssignSubmit(ModelMap model, @RequestParam(value = "id") String id, @RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String userId = (String) strToken.nextElement();
            employmentDao.assignUserToOrganization(userId, id);
        }
        return "console/directory/orgUserAssign";
    }

    @RequestMapping(value = "/console/directory/org/(*:id)/user/unassign", method = RequestMethod.POST)
    public String consoleOrgUserUnassign(@RequestParam(value = "id") String id, @RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String userId = (String) strToken.nextElement();
            employmentDao.unassignUserFromOrganization(userId, id);
        }
        return "console/directory/orgView";
    }

    @RequestMapping("/console/directory/dept/create")
    public String consoleDeptCreate(ModelMap model, @RequestParam("orgId") String orgId, @RequestParam(value = "parentId", required = false) String parentId) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("organization", organizationDao.getOrganization(orgId));
        model.addAttribute("department", new Department());
        if (parentId != null && parentId.trim().length() > 0) {
            model.addAttribute("parent", departmentDao.getDepartment(parentId));
        }
        return "console/directory/deptCreate";
    }

    @RequestMapping("/console/directory/dept/view/(*:id)")
    public String consoleDeptView(ModelMap model, @RequestParam("id") String id) {
        Department department = directoryManager.getDepartmentById(id);
        model.addAttribute("department", department);

        User hod = directoryManager.getDepartmentHod(id);
        model.addAttribute("hod", hod);

        if (department != null && department.getOrganization() != null) {
            Collection<Grade> grades = directoryManager.getGradesByOrganizationId(null, department.getOrganization().getId(), "name", false, null, null);
            model.addAttribute("grades", grades);
        }

        model.addAttribute("isCustomDirectoryManager", DirectoryUtil.isCustomDirectoryManager());

        return "console/directory/deptView";
    }

    @RequestMapping("/console/directory/dept/edit/(*:id)")
    public String consoleDeptEdit(ModelMap model, @RequestParam("id") String id, @RequestParam("orgId") String orgId, @RequestParam(value = "parentId", required = false) String parentId) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("organization", organizationDao.getOrganization(orgId));
        model.addAttribute("department", departmentDao.getDepartment(id));
        if (parentId != null && parentId.trim().length() > 0) {
            model.addAttribute("parent", departmentDao.getDepartment(parentId));
        }
        return "console/directory/deptEdit";
    }

    @RequestMapping(value = "/console/directory/dept/submit/(*:action)", method = RequestMethod.POST)
    public String consoleDeptSubmit(ModelMap model, @RequestParam("action") String action, @RequestParam("orgId") String orgId, @RequestParam(value = "parentId", required = false) String parentId, @ModelAttribute("department") Department department, BindingResult result) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        Organization organization = organizationDao.getOrganization(orgId);
        Department parent = null;
        if (parentId != null && parentId.trim().length() > 0) {
            parent = departmentDao.getDepartment(parentId);
        }

        // validate ID
        validator.validate(department, result);

        boolean invalid = result.hasErrors();
        if (!invalid) {
            // check error
            Collection<String> errors = new ArrayList<String>();

            if ("create".equals(action)) {
                // check id exist
                if (departmentDao.getDepartment(department.getId()) != null) {
                    errors.add("console.directory.department.error.label.idExists");
                } else {
                    department.setOrganization(organization);
                    if (parent != null) {
                        department.setParent(parent);
                    }
                    invalid = !departmentDao.addDepartment(department);
                }
            } else {
                Department d = departmentDao.getDepartment(department.getId());
                d.setName(department.getName());
                d.setDescription(department.getDescription());
                invalid = !departmentDao.updateDepartment(d);
            }

            if (!errors.isEmpty()) {
                model.addAttribute("errors", errors);
                invalid = true;
            }
        }

        if (invalid) {
            model.addAttribute("organization", organization);
            model.addAttribute("department", department);
            if (parent != null) {
                model.addAttribute("parent", parent);
            }
            if ("create".equals(action)) {
                return "console/directory/deptCreate";
            } else {
                return "console/directory/deptEdit";
            }
        } else {
            String id = organization.getId();
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath;
            if ("create".equals(action)) {
                if (parent != null) {
                    url += "/web/console/directory/dept/view/" + parent.getId();
                } else {
                    url += "/web/console/directory/org/view/" + StringEscapeUtils.escapeHtml(id);
                }
            } else {
                url += "/web/console/directory/dept/view/" + StringEscapeUtils.escapeHtml(department.getId());
            }
            model.addAttribute("url", url);
            return "console/dialogClose";
        }
    }

    @RequestMapping(value = "/console/directory/dept/delete", method = RequestMethod.POST)
    public String consoleDeptDelete(@RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            departmentDao.deleteDepartment(id);
        }
        return "console/directory/orgList";
    }

    @RequestMapping("/console/directory/dept/(*:id)/hod/set/view")
    public String consoleDeptHodSet(ModelMap model, @RequestParam(value = "id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("id", id);
        Department department = departmentDao.getDepartment(id);
        if (department != null && department.getOrganization() != null) {
            Collection<Grade> grades = directoryManager.getGradesByOrganizationId(null, department.getOrganization().getId(), "name", false, null, null);
            model.addAttribute("grades", grades);
        }
        return "console/directory/deptHodSetView";
    }

    @RequestMapping(value = "/console/directory/dept/(*:deptId)/hod/set/submit", method = RequestMethod.POST)
    public String consoleDeptHodSetSubmit(ModelMap model, @RequestParam(value = "deptId") String deptId, @RequestParam(value = "userId") String userId) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        employmentDao.assignUserAsDepartmentHOD(userId, deptId);
        return "console/directory/deptHodSetView";
    }

    @RequestMapping(value = "/console/directory/dept/(*:deptId)/hod/remove", method = RequestMethod.POST)
    public String consoleDeptHodRemove(@RequestParam(value = "deptId") String deptId, @RequestParam(value = "userId") String userId) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        employmentDao.unassignUserAsDepartmentHOD(userId, deptId);
        return "console/directory/deptView";
    }

    @RequestMapping("/console/directory/dept/(*:id)/user/assign/view")
    public String consoleDeptUserAssign(ModelMap model, @RequestParam(value = "id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("id", id);
        Department department = directoryManager.getDepartmentById(id);
        if (department != null && department.getOrganization() != null) {
            model.addAttribute("organizationId", department.getOrganization().getId());
        }
        return "console/directory/deptUserAssign";
    }

    @RequestMapping(value = "/console/directory/dept/(*:id)/user/assign/submit", method = RequestMethod.POST)
    public String consoleDeptUserAssignSubmit(ModelMap model, @RequestParam(value = "id") String id, @RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String userId = (String) strToken.nextElement();
            employmentDao.assignUserToDepartment(userId, id);
        }
        return "console/directory/deptUserAssign";
    }

    @RequestMapping(value = "/console/directory/dept/(*:id)/user/unassign", method = RequestMethod.POST)
    public String consoleDeptUserUnassign(@RequestParam(value = "id") String id, @RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String userId = (String) strToken.nextElement();
            employmentDao.unassignUserFromDepartment(userId, id);
        }
        return "console/directory/deptView";
    }

    @RequestMapping("/console/directory/grade/create")
    public String consoleGradeCreate(ModelMap model, @RequestParam("orgId") String orgId) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("organization", organizationDao.getOrganization(orgId));
        model.addAttribute("grade", new Grade());
        return "console/directory/gradeCreate";
    }

    @RequestMapping("/console/directory/grade/view/(*:id)")
    public String consoleGradeView(ModelMap model, @RequestParam("id") String id) {
        Grade grade = directoryManager.getGradeById(id);
        model.addAttribute("grade", grade);

        if (grade != null && grade.getOrganization() != null) {
            Collection<Department> departments = directoryManager.getDepartmentsByOrganizationId(null, grade.getOrganization().getId(), "name", false, null, null);
            model.addAttribute("departments", departments);
        }

        model.addAttribute("isCustomDirectoryManager", DirectoryUtil.isCustomDirectoryManager());
        return "console/directory/gradeView";
    }

    @RequestMapping("/console/directory/grade/edit/(*:id)")
    public String consoleGradeEdit(ModelMap model, @RequestParam("id") String id, @RequestParam("orgId") String orgId) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("organization", organizationDao.getOrganization(orgId));
        model.addAttribute("grade", gradeDao.getGrade(id));
        return "console/directory/gradeEdit";
    }

    @RequestMapping(value = "/console/directory/grade/submit/(*:action)", method = RequestMethod.POST)
    public String consoleGradeSubmit(ModelMap model, @RequestParam("action") String action, @RequestParam("orgId") String orgId, @ModelAttribute("grade") Grade grade, BindingResult result) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        Organization organization = organizationDao.getOrganization(orgId);

        // validate ID
        validator.validate(grade, result);

        boolean invalid = result.hasErrors();
        if (!invalid) {
            // check error
            Collection<String> errors = new ArrayList<String>();

            if ("create".equals(action)) {
                // check id exist
                if (gradeDao.getGrade(grade.getId()) != null) {
                    errors.add("console.directory.grade.error.label.idExists");
                } else {
                    grade.setOrganization(organization);
                    invalid = !gradeDao.addGrade(grade);
                }
            } else {
                Grade g = gradeDao.getGrade(grade.getId());
                g.setName(grade.getName());
                g.setDescription(grade.getDescription());
                invalid = !gradeDao.updateGrade(g);
            }

            if (!errors.isEmpty()) {
                model.addAttribute("errors", errors);
                invalid = true;
            }
        }

        if (invalid) {
            model.addAttribute("organization", organization);
            model.addAttribute("grade", grade);
            if ("create".equals(action)) {
                return "console/directory/gradeCreate";
            } else {
                return "console/directory/gradeEdit";
            }
        } else {
            String id = organization.getId();
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath;
            if ("create".equals(action)) {
                url += "/web/console/directory/org/view/" + id;
            } else {
                url += "/web/console/directory/grade/view/" + StringEscapeUtils.escapeHtml(grade.getId());
            }
            model.addAttribute("url", url);
            return "console/dialogClose";
        }
    }

    @RequestMapping(value = "/console/directory/grade/delete", method = RequestMethod.POST)
    public String consoleGradeDelete(@RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            gradeDao.deleteGrade(id);
        }
        return "console/directory/orgList";
    }

    @RequestMapping("/console/directory/grade/(*:id)/user/assign/view")
    public String consoleGradeUserAssign(ModelMap model, @RequestParam(value = "id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("id", id);
        Grade grade = directoryManager.getGradeById(id);
        if (grade != null && grade.getOrganization() != null) {
            model.addAttribute("organizationId", grade.getOrganization().getId());
        }
        return "console/directory/gradeUserAssign";
    }

    @RequestMapping(value = "/console/directory/grade/(*:id)/user/assign/submit", method = RequestMethod.POST)
    public String consoleGradeUserAssignSubmit(ModelMap model, @RequestParam(value = "id") String id, @RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String userId = (String) strToken.nextElement();
            employmentDao.assignUserToGrade(userId, id);
        }
        return "console/directory/gradeUserAssign";
    }

    @RequestMapping(value = "/console/directory/grade/(*:id)/user/unassign", method = RequestMethod.POST)
    public String consoleGradeUserUnassign(@RequestParam(value = "id") String id, @RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String userId = (String) strToken.nextElement();
            employmentDao.unassignUserFromGrade(userId, id);
        }
        return "console/directory/gradeView";
    }

    @RequestMapping("/console/directory/groups")
    public String consoleGroupList(ModelMap model) {
        Collection<Organization> organizations = directoryManager.getOrganizationsByFilter(null, "name", false, null, null);
        model.addAttribute("organizations", organizations);
        model.addAttribute("isCustomDirectoryManager", DirectoryUtil.isCustomDirectoryManager());
        return "console/directory/groupList";
    }

    @RequestMapping("/console/directory/group/create")
    public String consoleGroupCreate(ModelMap model) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        Collection<Organization> organizations = organizationDao.getOrganizationsByFilter(null, "name", false, null, null);
        model.addAttribute("organizations", organizations);
        model.addAttribute("group", new Group());
        return "console/directory/groupCreate";
    }

    @RequestMapping("/console/directory/group/view/(*:id)")
    public String consoleGroupView(ModelMap model, @RequestParam("id") String id) {
        model.addAttribute("group", directoryManager.getGroupById(id));
        model.addAttribute("isCustomDirectoryManager", DirectoryUtil.isCustomDirectoryManager());
        return "console/directory/groupView";
    }

    @RequestMapping("/console/directory/group/edit/(*:id)")
    public String consoleGroupEdit(ModelMap model, @RequestParam("id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        Collection<Organization> organizations = organizationDao.getOrganizationsByFilter(null, "name", false, null, null);
        model.addAttribute("organizations", organizations);
        Group group = groupDao.getGroup(id);
        if (group.getOrganization() != null) {
            group.setOrganizationId(group.getOrganization().getId());
        }
        model.addAttribute("group", group);
        return "console/directory/groupEdit";
    }

    @RequestMapping(value = "/console/directory/group/submit/(*:action)", method = RequestMethod.POST)
    public String consoleGroupSubmit(ModelMap model, @RequestParam("action") String action, @ModelAttribute("group") Group group, BindingResult result) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        // validate ID
        validator.validate(group, result);

        boolean invalid = result.hasErrors();
        if (!invalid) {
            // check error
            Collection<String> errors = new ArrayList<String>();

            if ("create".equals(action)) {
                // check id exist
                if (groupDao.getGroup(group.getId()) != null) {
                    errors.add("console.directory.group.error.label.idExists");
                } else {
                    if (group.getOrganizationId() != null && group.getOrganizationId().trim().length() > 0) {
                        group.setOrganization(organizationDao.getOrganization(group.getOrganizationId()));
                    }
                    invalid = !groupDao.addGroup(group);
                }
            } else {
                Group g = groupDao.getGroup(group.getId());
                group.setUsers(g.getUsers());
                if (group.getOrganizationId() != null && group.getOrganizationId().trim().length() > 0) {
                    group.setOrganization(organizationDao.getOrganization(group.getOrganizationId()));
                }
                invalid = !groupDao.updateGroup(group);
            }

            if (!errors.isEmpty()) {
                model.addAttribute("errors", errors);
                invalid = true;
            }
        }

        if (invalid) {
            Collection<Organization> organizations = organizationDao.getOrganizationsByFilter(null, "name", false, null, null);
            model.addAttribute("organizations", organizations);
            model.addAttribute("group", group);
            if ("create".equals(action)) {
                return "console/directory/groupCreate";
            } else {
                return "console/directory/groupEdit";
            }
        } else {
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath;
            url += "/web/console/directory/group/view/" + StringEscapeUtils.escapeHtml(group.getId());
            model.addAttribute("url", url);
            return "console/dialogClose";
        }
    }

    @RequestMapping(value = "/console/directory/group/delete", method = RequestMethod.POST)
    public String consoleGroupDelete(@RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            groupDao.deleteGroup(id);
        }
        return "console/directory/groupList";
    }

    @RequestMapping("/console/directory/group/(*:id)/user/assign/view")
    public String consoleGroupUserAssign(ModelMap model, @RequestParam(value = "id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        model.addAttribute("id", id);
        return "console/directory/groupUserAssign";
    }

    @RequestMapping(value = "/console/directory/group/(*:id)/user/assign/submit", method = RequestMethod.POST)
    public String consoleGroupUserAssignSubmit(ModelMap model, @RequestParam(value = "id") String id, @RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String userId = (String) strToken.nextElement();
            // an administrator account is skipped for a user who is not a system administrator, like the user delete does
            if (isUserAccountOutOfReach(userId)) {
                continue;
            }
            userDao.assignUserToGroup(userId, id);
        }
        return "console/directory/groupUserAssign";
    }

    @RequestMapping(value = "/console/directory/group/(*:id)/user/unassign", method = RequestMethod.POST)
    public String consoleGroupUserUnassign(@RequestParam(value = "id") String id, @RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String userId = (String) strToken.nextElement();
            // an administrator account is skipped for a user who is not a system administrator, like the user delete does
            if (isUserAccountOutOfReach(userId)) {
                continue;
            }
            userDao.unassignUserFromGroup(userId, id);
        }
        return "console/directory/groupList";
    }

    @RequestMapping("/console/directory/users")
    public String consoleUserList(ModelMap model) {
        Collection<Organization> organizations = directoryManager.getOrganizationsByFilter(null, "name", false, null, null);
        model.addAttribute("organizations", organizations);
        model.addAttribute("isCustomDirectoryManager", DirectoryUtil.isCustomDirectoryManager());
        return "console/directory/userList";
    }

    @RequestMapping("/console/directory/user/create")
    public String consoleUserCreate(ModelMap model) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        Collection<Organization> organizations = organizationDao.getOrganizationsByFilter(null, "name", false, null, null);
        model.addAttribute("organizations", organizations);

        // Fetch roles
        Collection<Role> roles = roleDao.getRoles(null, "name", false, null, null);
        model.addAttribute("roles", roles);

        // Check if the current user is a system manager
        boolean isSystemManager = WorkflowUtil.isCurrentUserInRole(WorkflowUserManager.ROLE_SYSTEM_MANAGER);

        if (isSystemManager && roles != null) {
            Iterator<Role> iterator = roles.iterator();
            while (iterator.hasNext()) {
                Role role = iterator.next();
                if (role != null && role.getId() != null && "ROLE_ADMIN".equalsIgnoreCase(role.getId().trim())) {
                    iterator.remove();
                }
            }
        }

        // Add timezones
        model.addAttribute("timezones", TimeZoneUtil.getList());

        Map<String, String> status = new HashMap<String, String>();
        status.put("1", "Active");
        status.put("0", "Inactive");
        model.addAttribute("status", status);

        UserSecurity us = DirectoryUtil.getUserSecurity();
        if (us != null) {
            model.addAttribute("userFormFooter", us.getUserCreationFormFooter());
        } else {
            model.addAttribute("userFormFooter", "");
        }

        User user = new User();
        user.setActive(1);
        Set<Role> userRoles = new HashSet<>();
        userRoles.add(roleDao.getRole("ROLE_USER"));
        user.setRoles(userRoles);
        model.addAttribute("user", user);
        model.addAttribute("employments", new HashSet<Employment>());
        return "console/directory/userCreate";
    }

    @RequestMapping("/console/directory/user/view/(*:id)")
    public String consoleUserView(ModelMap model, @RequestParam("id") String id) {
        User user = directoryManager.getUserById(id);

        model.addAttribute("user", user);

        if (user != null) {
            //get only 1st employment
            if (user.getEmployments() != null && user.getEmployments().size() > 0) {
                Employment employment = (Employment) user.getEmployments().iterator().next();
                model.addAttribute("employment", directoryManager.getEmployment(employment.getId()));
            }

            //get roles
            String roles = "";
            if (user.getRoles() != null && user.getRoles().size() > 0) {
                for (Role role : (Set<Role>) user.getRoles()) {
                    roles += role.getName() + ", ";
                }

                //remove trailing comma
                roles = roles.substring(0, roles.length() - 2);
            }
            model.addAttribute("roles", roles);
            
            StringBuilder addOnButtons = new StringBuilder();
            UserSecurity us = DirectoryUtil.getUserSecurity();
            if (us != null) {
                addOnButtons.append(us.getUserDetailsButtons(user));
            }

            //if user is readonly and it is store in user dao, add set active/inactive button
            if (user.getReadonly() && userDao.getUserById(user.getId()) != null) {
                Map data = new HashMap();
                data.put("user", user);
                //retrieve the button template. It is just using the AjaxUniversalTheme for retrieving, nothing related to the theme
                addOnButtons.append(pluginManager.getPluginFreeMarkerTemplate(data, "org.joget.apps.userview.lib.AjaxUniversalTheme", "/templates/userActiveBtn.ftl", null));
            }
            model.addAttribute("addOnButtons", addOnButtons.toString());
        }

        model.addAttribute("isCustomDirectoryManager", DirectoryUtil.isCustomDirectoryManager());

        return "console/directory/userView";
    }

    /**
     * Whether the current user may not change or delete this directory user: an administrator account (a stored
     * ROLE_ADMIN or ROLE_SYSADMIN, in any letter case) is out of reach for anyone but a real system administrator (see
     * {@link EnhancedWorkflowUserManager#isRealSystemAdmin}: a stored administrator or System Manager role of their
     * own, not an app designer's per-request elevation). Fails closed: when the account's roles cannot be read, anyone
     * else is refused.
     */
    protected boolean isAdministratorAccountOutOfReach(String username) {
        if (username == null || EnhancedWorkflowUserManager.isRealSystemAdmin(workflowUserManager, directoryManager)) {
            return false;
        }
        try {
            return isAdministratorAccount(roleDao.getUserRoles(username, null, null, null, null));
        } catch (Exception e) {
            LogUtil.debug(ConsoleWebController.class.getName(), "Unable to read the roles of user '" + username + "': " + e.getMessage());
            return true;
        }
    }

    /** Whether this user id (as the group page submits it) is an administrator account the current user may not change. */
    private boolean isUserAccountOutOfReach(String userId) {
        String id = (userId != null) ? userId.trim() : userId;
        User target = (id != null) ? userDao.getUserById(id) : null;
        return isAdministratorAccountOutOfReach(target != null ? target.getUsername() : id);
    }

    /**
     * Whether stored directory roles make an administrator account: ROLE_ADMIN or ROLE_SYSADMIN, in any letter case or
     * with spaces (a case-insensitive collation joins those to the real role at login). Null (the roles could not be
     * read) counts as one, so the caller fails closed.
     */
    static boolean isAdministratorAccount(Collection<Role> storedRoles) {
        if (storedRoles == null) {
            return true;
        }
        for (Role role : storedRoles) {
            String roleId = (role != null && role.getId() != null) ? role.getId().trim() : "";
            if (WorkflowUserManager.ROLE_ADMIN.equalsIgnoreCase(roleId) || "ROLE_SYSADMIN".equalsIgnoreCase(roleId)) {
                return true;
            }
        }
        return false;
    }

    @RequestMapping(value = "/json/console/directory/user/status/(*:id)/toggle", method = RequestMethod.POST)
    public void consoleUserToggleStatus(Writer writer, HttpServletResponse response, @RequestParam(value = "callback", required = false) String callback, @RequestParam("id") String id) throws IOException {
        User user = userDao.getUser(id);

        if (user != null && isAdministratorAccountOutOfReach(user.getUsername())) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        if (user != null) {
            if (user.getActive() == 1) {
                user.setActive(0);
            } else {
                user.setActive(1);
            }
            userDao.updateUser(user);

            JSONObject result = new JSONObject();
            result.put("active", user.getActive());

            AppUtil.writeJson(writer, result, callback);
        } else {
            response.sendError(HttpStatus.SC_NOT_FOUND);
        }
    }

    @RequestMapping("/console/directory/user/edit/(*:id)")
    public String consoleUserEdit(ModelMap model, @RequestParam("id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }

        User user = userDao.getUserById(id);
        if (user == null || user.getReadonly() || isAdministratorAccountOutOfReach(user.getUsername())) {
            return "error404";
        }

        Collection<Organization> organizations = organizationDao.getOrganizationsByFilter(null, "name", false, null, null);
        model.addAttribute("organizations", organizations);

        // Fetch roles
        Collection<Role> roles = roleDao.getRoles(null, "name", false, null, null);
        model.addAttribute("roles", roles);

        // Check if the current user is a system admin
        boolean isSystemManager = WorkflowUtil.isCurrentUserInRole(WorkflowUserManager.ROLE_SYSTEM_MANAGER);

        if (isSystemManager && roles != null) {
            Iterator<Role> iterator = roles.iterator();
            while (iterator.hasNext()) {
                Role role = iterator.next();
                if (role != null && role.getId() != null && "ROLE_ADMIN".equalsIgnoreCase(role.getId().trim())) {
                    iterator.remove();
                }
            }
        }

        // Add timezones
        model.addAttribute("timezones", TimeZoneUtil.getList());

        Map<String, String> status = new HashMap<String, String>();
        status.put("1", "Active");
        status.put("0", "Inactive");
        model.addAttribute("status", status);

        model.addAttribute("user", user);

        Employment employment = null;
        if (user.getEmployments() != null && user.getEmployments().size() > 0) {
            employment = (Employment) user.getEmployments().iterator().next();
        } else {
            employment = new Employment();
        }

        model.addAttribute("employeeCode", employment.getEmployeeCode());
        model.addAttribute("employeeRole", employment.getRole());
        model.addAttribute("employeeStartDate", employment.getStartDate());
        model.addAttribute("employeeEndDate", employment.getEndDate());
        model.addAttribute("employments", (user.getEmployments() != null)?user.getEmployments():(new HashSet<Employment>()));
        
        UserSecurity us = DirectoryUtil.getUserSecurity();
        if (us != null) {
            model.addAttribute("userFormFooter", us.getUserEditingFormFooter(user));
        } else {
            model.addAttribute("userFormFooter", "");
        }
        
        return "console/directory/userEdit";
    }

    @RequestMapping(value = "/console/directory/user/submit/(*:action)", method = RequestMethod.POST)
    public String consoleUserSubmit(ModelMap model, @RequestParam("action") String action, @ModelAttribute("user") User user, BindingResult result,
            @RequestParam(value = "employeeCode", required = false) String employeeCode, @RequestParam(value = "employeeRole", required = false) String employeeRole,
            @RequestParam(value = "employeeDeptOrganization", required = false) String[] employeeDeptOrganization,
            @RequestParam(value = "employeeDepartment", required = false) String[] employeeDepartment,
            @RequestParam(value = "employeeDepartmentHod", required = false) String[] employeeDepartmentHod, 
            @RequestParam(value = "employeeGradeOrganization", required = false) String[] employeeGradeOrganization,
            @RequestParam(value = "employeeGrade", required = false) String[] employeeGrade,
            @RequestParam(value = "employeeStartDate", required = false) String employeeStartDate, @RequestParam(value = "employeeEndDate", required = false) String employeeEndDate) {
        
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }

        // validate ID
        validator.validate(user, result);

        UserSecurity us = DirectoryUtil.getUserSecurity();
        User u = null;

        boolean invalid = result.hasErrors();
        if (!invalid) {
            // check error
            Collection<String> errors = new ArrayList<String>();
            
            if ("create".equals(action)) {
                // check username exist
                if (directoryManager.getUserByUsername(user.getUsername()) != null || (us != null && us.isDataExist(user.getUsername()))) {
                    errors.add(ResourceBundleUtil.getMessage("console.directory.user.error.label.usernameExists"));
                }

                errors.addAll(validateInput(user.getFirstName(), user.getLastName(), employeeCode, employeeRole));
                
                if (us != null) {
                    Collection<String> validationErrors = us.validateUserOnInsert(user);
                    if (validationErrors != null && !validationErrors.isEmpty()) {
                        errors.addAll(validationErrors);
                    }
                }
                
                errors.addAll(validateEmploymentDate(employeeStartDate, employeeEndDate));

                if (errors.isEmpty()) {
                    user.setId(user.getUsername());
                    if (user.getPassword() != null && !user.getPassword().trim().isEmpty()) {
                        user.setConfirmPassword(user.getPassword());
                        if (us != null) {
                            user.setPassword(us.encryptPassword(user.getUsername(), user.getPassword()));
                        } else {
                            //md5 password
                            user.setPassword(StringUtil.md5Base16(user.getPassword()));
                        }
                    }

                    //set roles
                    if (user.getRoles() != null && user.getRoles().size() > 0) {
                        Set roles = new HashSet();
                        for (String roleId : (Set<String>) user.getRoles()) {
                            roles.add(roleDao.getRole(roleId));
                        }
                        user.setRoles(roles);
                    }

                    invalid = !userDao.addUser(user);

                    if (us != null && !invalid) {
                        us.insertUserPostProcessing(user);
                    }
                    u = user;
                }
            } else {
                user.setUsername(user.getId());
                
                if (us != null) {
                    Collection<String> validationErrors = us.validateUserOnUpdate(user);
                    if (validationErrors != null && !validationErrors.isEmpty()) {
                        errors.addAll(validationErrors);
                    }
                }
                
                errors.addAll(validateInput(user.getFirstName(), user.getLastName(), employeeCode, employeeRole));
                errors.addAll(validateEmploymentDate(employeeStartDate, employeeEndDate));
                // roles are read by username, which can differ from the id the form submits
                User submittedTarget = userDao.getUserById(user.getId());
                if (isAdministratorAccountOutOfReach(submittedTarget != null ? submittedTarget.getUsername() : user.getId())) {
                    errors.add(ResourceBundleUtil.getMessage("console.directory.user.error.label.administratorAccount"));
                }
                
                if (errors.isEmpty()) {
                    boolean passwordReset = false;

                    u = userDao.getUserById(user.getId());
                    if (u == null || u.getReadonly()) {
                        return "error404";
                    }
                    
                    String firstName = user.getFirstName();
                    String lastName = user.getLastName();

                    u.setFirstName(firstName);
                    u.setLastName(lastName);
                    u.setEmail(user.getEmail());
                    if (user.getPassword() != null && !user.getPassword().trim().isEmpty()) {
                        u.setConfirmPassword(user.getPassword());
                        sessionInvalidationService.onPasswordChanged(u.getUsername(), WorkflowUtil.getHttpServletRequest());
                        if (us != null) {
                            passwordReset = true;
                            u.setPassword(us.encryptPassword(user.getUsername(), user.getPassword()));
                        } else {
                            //md5 password
                            u.setPassword(StringUtil.md5Base16(user.getPassword()));
                        }
                    }


                    boolean isSystemManager = WorkflowUtil.isCurrentUserInRole(WorkflowUserManager.ROLE_SYSTEM_MANAGER);

                    if (isSystemManager) {
                         // Set roles and handle
                        if (user.getRoles() == null || user.getRoles().isEmpty()) {
                            // Check if the user previously had ROLE_ADMIN
                            if (u.getRoles() != null) {
                                boolean hadAdminRole = false;
                                for (Role existingRole : (Set<Role>) u.getRoles()) {
                                    if ("ROLE_ADMIN".equalsIgnoreCase(existingRole.getId())) {
                                        hadAdminRole = true;
                                        break;
                                    }
                                }

                                if (hadAdminRole) {
                                    // Preserve only ROLE_ADMIN if it was previously assigned
                                    Set<Role> updatedRoles = new HashSet<>();
                                    Role adminRole = roleDao.getRole("ROLE_ADMIN");
                                    if (adminRole != null) {
                                        updatedRoles.add(adminRole);
                                    }
                                    u.setRoles(updatedRoles);
                                } else {
                                    // Keep all previous roles intact
                                    u.setRoles(new HashSet<>(u.getRoles()));
                                }
                            }
                        } else {

                            // Process the roles as usual
                            Set<Role> updatedRoles = new HashSet<>();

                            for (String roleId : (Set<String>) user.getRoles()) {
                                updatedRoles.add(roleDao.getRole(roleId));
                            }

                            // Retain ROLE_ADMIN if the user already has it
                            if (u.getRoles() != null) {
                                for (Role existingRole : (Set<Role>) u.getRoles()) {
                                    if ("ROLE_ADMIN".equalsIgnoreCase(existingRole.getId())) {
                                        updatedRoles.add(existingRole);
                                        break; // Ensure only one instance of ROLE_ADMIN is added
                                    }
                                }
                            }

                            u.setRoles(updatedRoles);
                        }
                    } else {
                        //set roles
                        if (user.getRoles() != null && user.getRoles().size() > 0) {
                            Set roles = new HashSet();
                            for (String roleId : (Set<String>) user.getRoles()) {
                                roles.add(roleDao.getRole(roleId));
                            }
                            u.setRoles(roles);
                        }
                    }

                    u.setTimeZone(user.getTimeZone());
                    u.setActive(user.getActive());

                    invalid = !userDao.updateUser(u);
                    if (us != null && !invalid) {
                        us.updateUserPostProcessing(u);
                        if (passwordReset) {
                            us.passwordResetPostProcessing(u);
                            HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
                            //Make sure not to log out the current user
                            if (request != null && user.getUsername().equals(workflowUserManager.getCurrentUsername())) {
                                sessionInvalidationService.setupUserSession(request, user.getUsername());
                            }
                        }
                    }
                }
            }

            if (!errors.isEmpty()) {
                model.addAttribute("errors", errors);
                invalid = true;
            }
        }

        if (invalid || u == null) {
            Collection<Organization> organizations = organizationDao.getOrganizationsByFilter(null, "name", false, null, null);
            model.addAttribute("organizations", organizations);
            model.addAttribute("roles", roleDao.getRoles(null, "name", false, null, null));
            model.addAttribute("timezones", TimeZoneUtil.getList());

            Map<String, String> status = new HashMap<String, String>();
            status.put("1", "Active");
            status.put("0", "Inactive");
            model.addAttribute("status", status);

            model.addAttribute("user", user);

            model.addAttribute("employeeCode", employeeCode);
            model.addAttribute("employeeRole", employeeRole);
            model.addAttribute("employeeStartDate", employeeStartDate);
            model.addAttribute("employeeEndDate", employeeEndDate);
            
            //convert department & grade to employments
            Collection<Employment> employments = new ArrayList<Employment>();
            if (employeeDepartment != null) {
                for (int i = 0; i < employeeDepartment.length; i++) {
                    Employment t = new Employment();
                    t.setOrganizationId(employeeDeptOrganization[i]);
                    t.setDepartmentId(employeeDepartment[i]);
                    if ("true".equalsIgnoreCase(employeeDepartmentHod[i])) {
                        Set<String> hod = new HashSet<String>();
                        hod.add(employeeDepartment[i]);
                        t.setHods(hod);
                    }
                    if (employeeGradeOrganization != null) {
                        for (int j = 0; j < employeeGradeOrganization.length; j++) {
                            if (employeeGradeOrganization[j].equals(employeeDeptOrganization[i])) {
                                t.setGradeId(employeeGrade[j]);
                            }
                        }
                    }
                    employments.add(t);
                }
            }
            model.addAttribute("employments", employments);
            
            if (us != null) {
                if ("create".equals(action)) {
                    model.addAttribute("userFormFooter", us.getUserCreationFormFooter());
                } else {
                    model.addAttribute("userFormFooter", us.getUserEditingFormFooter(user));
                }
            } else {
                model.addAttribute("userFormFooter", "");
            }
            
            if ("create".equals(action)) {
                return "console/directory/userCreate";
            } else {
                return "console/directory/userEdit";
            }
        } else {
            //set employment detail
            Employment employment = null;
            if ("create".equals(action)) {
                employment = new Employment();
            } else {
                try {
                    employment = (Employment) u.getEmployments().iterator().next();
                } catch (Exception e) {
                    employment = new Employment();
                }
            }
            
            employment.setUserId(user.getId());
            employment.setEmployeeCode(employeeCode);
            employment.setRole(employeeRole);
            DateFormat df = new SimpleDateFormat("yyyy-MM-dd");
            try {
                if (employeeStartDate != null && employeeStartDate.trim().length() > 0) {
                    employment.setStartDate(df.parse(employeeStartDate));
                } else {
                    employment.setStartDate(null);
                }
                if (employeeEndDate != null && employeeEndDate.trim().length() > 0) {
                    employment.setEndDate(df.parse(employeeEndDate));
                } else {
                    employment.setEndDate(null);
                }
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "Set Employee Date error");
            }
            if (employment.getId() == null) {
                employment.setUser(user);
                employmentDao.addEmployment(employment);
            } else {
                employmentDao.updateEmployment(employment);
            }

            //handle departments & grade
            Set<String> existingDepartments = new HashSet<String>();
            Set<String> existingHods = new HashSet<String>();
            Set<String> existingGrades = new HashSet<String>();
            Set<String> existingOrgs = new HashSet<String>();
            if (u.getEmployments() != null && !u.getEmployments().isEmpty()) {
                for (Employment e : (Set<Employment>) u.getEmployments()) {
                    if (e.getDepartmentId() != null) {
                        existingDepartments.add(e.getDepartmentId());
                    }
                    if (e.getHods() != null && !e.getHods().isEmpty()) {
                        existingHods.add(e.getDepartmentId());
                    }
                    if (e.getGradeId() != null) {
                        existingGrades.add(e.getGradeId());
                    }
                    if (e.getOrganizationId() != null) {
                        existingOrgs.add(e.getOrganizationId());
                    }
                }
            }
            if (employeeDepartment != null) {
                for (int i = 0; i < employeeDepartment.length; i++) {
                    if (employeeDepartment[i].isEmpty()) { //if department id is empty
                        if (existingOrgs.contains(employeeDeptOrganization[i])) {
                            existingOrgs.remove(employeeDeptOrganization[i]);
                        } else if (!employeeDeptOrganization[i].isEmpty()) {
                            employmentDao.assignUserToOrganization(u.getId(), employeeDeptOrganization[i]);
                        }
                    } else {
                        if (existingDepartments.contains(employeeDepartment[i])) {
                            existingDepartments.remove(employeeDepartment[i]);
                        } else {
                            employmentDao.assignUserToDepartment(u.getId(), employeeDepartment[i]);
                        }
                        existingOrgs.remove(employeeDeptOrganization[i]);

                        if ("true".equalsIgnoreCase(employeeDepartmentHod[i])) {
                            if (existingHods.contains(employeeDepartment[i])) {
                                existingHods.remove(employeeDepartment[i]);
                            } else {
                                employmentDao.assignUserAsDepartmentHOD(u.getId(), employeeDepartment[i]);
                            }
                        }
                    }
                }
            }
            if (employeeGrade != null) {
                for (int i = 0; i < employeeGrade.length; i++) {
                    if (existingGrades.contains(employeeGrade[i])) {
                        existingGrades.remove(employeeGrade[i]);
                    } else {
                        employmentDao.assignUserToGrade(u.getId(), employeeGrade[i]);
                    }
                    existingOrgs.remove(employeeGradeOrganization[i]);
                }
            }
            for (String d : existingHods) {
                employmentDao.unassignUserAsDepartmentHOD(u.getId(), d);
            }
            for (String d : existingDepartments) {
                employmentDao.unassignUserFromDepartment(u.getId(), d);
            }
            for (String d : existingGrades) {
                employmentDao.unassignUserFromGrade(u.getId(), d);
            }
            //if user not assign to any dept & grade of an org, remove the org
            for (String d : existingOrgs) {
                employmentDao.unassignUserFromOrganization(u.getId(), d);
            }
            
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath;
            url += "/web/console/directory/user/view/" + StringEscapeUtils.escapeHtml(user.getId()) + ".";
            model.addAttribute("url", url);
            return "console/dialogClose";
        }
    }

    @RequestMapping(value = "/console/directory/user/delete", method = RequestMethod.POST)
    public String consoleUserDelete(@RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        String currentUsername = workflowUserManager.getCurrentUsername();
        
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            
            // an administrator account is out of reach for a non-administrator: skipped, like the current user
            User deleteTarget = (id != null) ? userDao.getUserById(id) : null;
            // deleteUser removes the account whose username is the token, so that account is checked; the account with
            // that id is checked too
            if (id != null && !id.equals(currentUsername)
                    && !isAdministratorAccountOutOfReach(id)
                    && !(deleteTarget != null && isAdministratorAccountOutOfReach(deleteTarget.getUsername()))) {
                userDao.deleteUser(id);

                UserSecurity us = DirectoryUtil.getUserSecurity();
                if (us != null) {
                    us.deleteUserPostProcessing(id);
                }
            }
        }
        return "console/directory/userList";
    }

    @RequestMapping("/console/directory/user/(*:id)/group/assign/view")
    public String consoleUserGroupAssign(ModelMap model, @RequestParam(value = "id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        User user = userDao.getUserById(id);
        if (user == null || user.getReadonly() || isAdministratorAccountOutOfReach(user.getUsername())) {
            return "error404";
        }

        model.addAttribute("id", id);
        Collection<Organization> organizations = organizationDao.getOrganizationsByFilter(null, "name", false, null, null);
        model.addAttribute("organizations", organizations);
        return "console/directory/userGroupAssign";
    }

    @RequestMapping("/console/directory/user/(*:id)/reportTo/assign/view")
    public String consoleUserReportToAssign(ModelMap model, @RequestParam(value = "id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        
        User user = userDao.getUserById(id);
        if (user == null || user.getReadonly() || isAdministratorAccountOutOfReach(user.getUsername())) {
            return "error404";
        }

        model.addAttribute("id", id);
        if (user != null && user.getEmployments() != null && user.getEmployments().size() > 0) {
            Employment e = (Employment) user.getEmployments().iterator().next();
            Collection<Department> departments = directoryManager.getDepartmentsByOrganizationId(null, e.getOrganizationId(), "name", false, null, null);
            Collection<Grade> grades = directoryManager.getGradesByOrganizationId(null, e.getOrganizationId(), "name", false, null, null);
            model.addAttribute("organizationId", e.getOrganizationId());
            model.addAttribute("departments", departments);
            model.addAttribute("grades", grades);
        }
        return "console/directory/userReportToAssign";
    }

    @RequestMapping(value = "/console/directory/user/(*:id)/reportTo/assign/submit", method = RequestMethod.POST)
    public String consoleUserReportToAssignSubmit(ModelMap model, @RequestParam(value = "id") String id, @RequestParam(value = "userId") String userId) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        User user = userDao.getUserById(id);
        if (user == null || user.getReadonly() || isAdministratorAccountOutOfReach(user.getUsername())) {
            return "error404";
        }

        employmentDao.assignUserReportTo(id, userId);
        return "console/directory/userReportToAssign";
    }

    @RequestMapping(value = "/console/directory/user/(*:id)/reportTo/unassign", method = RequestMethod.POST)
    public String consoleUserReportToUnassign(@RequestParam(value = "id") String id) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        User user = userDao.getUserById(id);
        if (user == null || user.getReadonly() || isAdministratorAccountOutOfReach(user.getUsername())) {
            return "error404";
        }

        employmentDao.unassignUserReportTo(id);
        return "console/directory/userView";
    }

    @RequestMapping(value = "/console/directory/user/(*:id)/group/assign/submit", method = RequestMethod.POST)
    public String consoleUserGroupAssignSubmit(ModelMap model, @RequestParam(value = "id") String id, @RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        User user = userDao.getUserById(id);
        if (user == null || user.getReadonly() || isAdministratorAccountOutOfReach(user.getUsername())) {
            return "error404";
        }

        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String groupId = (String) strToken.nextElement();
            userDao.assignUserToGroup(id, groupId);
        }
        return "console/directory/userGroupAssign";
    }

    @RequestMapping(value = "/console/directory/user/(*:id)/group/unassign", method = RequestMethod.POST)
    public String consoleUserGroupUnassign(@RequestParam(value = "id") String id, @RequestParam(value = "ids") String ids) {
        if (DirectoryUtil.isCustomDirectoryManager()) {
            return "error404";
        }
        User user = userDao.getUserById(id);
        if (user == null || user.getReadonly() || isAdministratorAccountOutOfReach(user.getUsername())) {
            return "error404";
        }

        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String groupId = (String) strToken.nextElement();
            userDao.unassignUserFromGroup(id, groupId);
        }
        return "console/directory/userList";
    }

    @RequestMapping("/console/profile")
    public String profile(ModelMap map, HttpServletResponse response) throws IOException{
        User user = userDao.getUser(workflowUserManager.getCurrentUsername());
        
        if (user == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }
        
        map.addAttribute("user", user);
        map.addAttribute("timezones", TimeZoneUtil.getList());

        String enableUserLocale = setupManager.getSettingValue("enableUserLocale");
        Map<String, String> localeStringList = new TreeMap<String, String>();
        if (enableUserLocale != null && enableUserLocale.equalsIgnoreCase("true")) {
            String userLocale = setupManager.getSettingValue("userLocale");
            Collection<String> locales = new HashSet();
            locales.addAll(Arrays.asList(userLocale.split(",")));

            Locale[] localeList = Locale.getAvailableLocales();
            for (int x = 0; x < localeList.length; x++) {
                String code = localeList[x].toString();
                if (locales.contains(code)) {
                    localeStringList.put(code, code + " - " +localeList[x].getDisplayName(LocaleContextHolder.getLocale()));
                }
            }
        }

        StringBuilder sbProfileFooter = new StringBuilder();

        // Get profile footer from DirectoryUtil
        String profileFormFooter = DirectoryUtil.getProfileFormFooter(user);
        sbProfileFooter.append(profileFormFooter);

        UserSecurity us = DirectoryUtil.getUserSecurity();
        if (us != null) {
            map.addAttribute("policies", us.passwordPolicies());
            sbProfileFooter.append(us.getUserProfileFooter(user));
        } else {
            map.addAttribute("policies", "");
        }

        map.addAttribute("userProfileFooter", sbProfileFooter.toString());
        map.addAttribute("enableUserLocale", enableUserLocale);
        map.addAttribute("localeStringList", localeStringList);

        return "console/profile";
    }

    @RequestMapping(value = "/console/profile/submit", method = RequestMethod.POST)
    public String profileSubmit(ModelMap model, HttpServletRequest request, HttpServletResponse response, @ModelAttribute("user") User user, BindingResult result) throws IOException {
        User currentUser = userDao.getUser(workflowUserManager.getCurrentUsername());
        
        if (currentUser == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }
        
        Collection<String> errors = new ArrayList<String>();
        Collection<String> passwordErrors = new ArrayList<String>();
        
        boolean authenticated = false;
        
        if (!currentUser.getUsername().equals(user.getUsername())) {
            HttpSession session = request.getSession(false);
            if (session != null) {
                session.invalidate();
            }
        } else {
            try {
                if (directoryManager.authenticate(currentUser.getUsername(), user.getOldPassword())) {
                    authenticated = true;
                }
            } catch (Exception e) {
            }
        }
        
        
        UserSecurity us = DirectoryUtil.getUserSecurity();

        if (!authenticated) {
            if (errors == null) {
                errors = new ArrayList<String>();
            }
            errors.add(ResourceBundleUtil.getMessage("console.directory.user.error.label.authenticationFailed"));
        } else {
            errors.addAll(validateInput(user.getFirstName(), user.getLastName()));
            
            if (us != null) {
                Collection<String> validationErrors = us.validateUserOnProfileUpdate(user);
                if (validationErrors != null && !validationErrors.isEmpty()) {
                    errors.addAll(validationErrors);
                }
            }

            if (user.getPassword() != null && !user.getPassword().isEmpty() && us != null) {
                passwordErrors = us.validatePassword(user.getUsername(), user.getOldPassword(), user.getPassword(), user.getConfirmPassword());   
            }
        }

        if (!authenticated || (passwordErrors != null && !passwordErrors.isEmpty()) || (errors != null && !errors.isEmpty())) {
            model.addAttribute("passwordErrors", passwordErrors);
            model.addAttribute("errors", errors);
            model.addAttribute("user", user);
            model.addAttribute("timezones", TimeZoneUtil.getList());

            String enableUserLocale = setupManager.getSettingValue("enableUserLocale");
            Map<String, String> localeStringList = new TreeMap<String, String>();
            if (enableUserLocale != null && enableUserLocale.equalsIgnoreCase("true")) {
                String userLocale = setupManager.getSettingValue("userLocale");
                Collection<String> locales = new HashSet();
                locales.addAll(Arrays.asList(userLocale.split(",")));

                Locale[] localeList = Locale.getAvailableLocales();
                for (int x = 0; x < localeList.length; x++) {
                    String code = localeList[x].toString();
                    if (locales.contains(code)) {
                        localeStringList.put(code, code + " - " + localeList[x].getDisplayName(LocaleContextHolder.getLocale()));
                    }
                }
            }
            model.addAttribute("enableUserLocale", enableUserLocale);
            model.addAttribute("localeStringList", localeStringList);

            // Get profile footer from IdP Manager
            StringBuilder sbProfileFooter = new StringBuilder();
            IdentityProviderManager identityProviderManager = IdpMfaUtil.getIdpManager();
            if (identityProviderManager != null) {
                String idpProfileFooter = identityProviderManager.getProfileFooterHtml(currentUser);
                sbProfileFooter.append(idpProfileFooter);
            }

            if (us != null) {
                model.addAttribute("policies", us.passwordPolicies());
                sbProfileFooter.append(us.getUserProfileFooter(currentUser));
            } else {
                model.addAttribute("policies", "");
                model.addAttribute("userProfileFooter", "");
            }
            model.addAttribute("userProfileFooter", sbProfileFooter.toString());

            return "console/profile";
        } else {
            if (currentUser.getUsername().equals(user.getUsername())) {
                String firstName = user.getFirstName();
                String lastName = user.getLastName();
                            
                currentUser.setFirstName(firstName);
                currentUser.setLastName(lastName);               
                currentUser.setEmail(user.getEmail());
                currentUser.setTimeZone(user.getTimeZone());
                currentUser.setLocale(user.getLocale());
                if (user.getPassword() != null && user.getConfirmPassword() != null && user.getPassword().length() > 0 && user.getPassword().equals(user.getConfirmPassword())) {
                    if (us != null) {
                        currentUser.setPassword(us.encryptPassword(user.getUsername(), user.getPassword()));
                    } else {
                        currentUser.setPassword(StringUtil.md5Base16(user.getPassword()));
                    }
                    currentUser.setConfirmPassword(user.getPassword());

                    sessionInvalidationService.onPasswordChanged(currentUser.getUsername(), request);
                }
                userDao.updateUser(currentUser);

                if (us != null) {
                    us.updateUserProfilePostProcessing(currentUser);
                }
            }
        }

        return "console/dialogClose";
    }

    private Collection<String> validateInput(String... values) {
        Collection<String> errors = new ArrayList<String>();
        for (String value : values) {
            if (!StringUtil.isValidInput(value)) {
                errors.add(ResourceBundleUtil.getMessage("form.defaultvalidator.err.htmlNotAllowed"));
                break;
            }
        }
        return errors;
    }

    @RequestMapping("/console/app/menu")
    public String consoleMenuAppList(ModelMap model) {
        Collection<AppDefinition> appDefinitionList = appDefinitionDao.findLatestVersions(null, null, null, "name", Boolean.FALSE, null, null);
        model.addAttribute("appDefinitionList", appDefinitionList);
        return "console/apps/appMenu";
    }

    @RequestMapping("/console/app/create")
    public String consoleAppCreate(ModelMap model, @RequestParam(value = "templateAppId", required = false) String templateAppId) {
        model.addAttribute("appDefinition", new AppDefinition());
        
        Collection<AppDefinition> appDefinitionList = appService.getUnprotectedAppList();
        model.addAttribute("appList", appDefinitionList);
        
        Map<String, String> templateAppList = MarketplaceUtil.getTemplateOptions();
        model.addAttribute("templateAppList", templateAppList);
        
        model.addAttribute("pluginOptions", AppUtil.getCreateAppOptions());
        
        if (templateAppId != null && !templateAppId.isEmpty()) {
            model.addAttribute("type", "template");
            model.addAttribute("templateAppId", StringUtil.stripAllHtmlTag(templateAppId));
        } else {
            model.addAttribute("type", "");
        }
        
        return "console/apps/appCreate";
    }

    @RequestMapping(value = "/console/app/submit", method = RequestMethod.POST)
    public String consoleAppSubmit(ModelMap model, HttpServletRequest request, @ModelAttribute("appDefinition") AppDefinition appDefinition, BindingResult result, 
            @RequestParam(value = "copyAppId", required = false) String copyAppId, @RequestParam(value = "templateAppId", required = false) String templateAppId, 
            @RequestParam(value = "tablePrefix", required = false) String tablePrefix, 
            @RequestParam(value = "type", required = false) String type, 
            @RequestParam(value = "pluginProperties", required = false) String properties) {

        // Set the creator's details
        String currentUser = WorkflowUtil.getCurrentUsername();
        appDefinition.setCreatedBy(currentUser);

        // Validate ID
        validator.validate(appDefinition, result);
        
        Map<String, Plugin> pluginOptions = AppUtil.getCreateAppOptions();

        boolean invalid = result.hasErrors();
        if (!invalid) {
            Collection<String> errors = new ArrayList<String>();
            
            if (pluginOptions.containsKey(type)) {
                // check for duplicate, so that the plugin no need to check this again
                AppDefinition appDef = appDefinitionDao.loadById(appDefinition.getAppId());
                if (appDef != null) {
                    errors.add("console.app.error.label.idExists");
                    invalid = true;
                } else {    
                    errors = AppUtil.executeCreateAppOptionPlugin((CreateAppOption) pluginManager.getPlugin(type), properties, appDefinition.getAppId(), appDefinition.getName(), request);
                    if (errors != null && !errors.isEmpty()) {
                        model.addAttribute("pluginErrors", errors);
                        invalid = true;
                    }
                }
            } else if (templateAppId != null && !templateAppId.isEmpty()) {
                errors = appService.createAppDefinitionFromTemplate(appDefinition, templateAppId, tablePrefix);
                if (!errors.isEmpty()) {
                    model.addAttribute("errors", errors);
                    invalid = true;
                }
            } else {
                // create app
                AppDefinition copy = null;
                if (copyAppId != null && !copyAppId.isEmpty()) {
                    Long copyVersion = appService.getPublishedVersion(copyAppId);
                    copy = appService.getAppDefinition(copyAppId, (copyVersion != null)?copyVersion.toString():null);
                }

                try {
                    errors = appService.createAppDefinition(appDefinition, copy, tablePrefix);
                } catch (ImportAppException e) {
                    // the copy was rolled back and the transaction could not commit; the service logged it
                    errors.add("console.app.error.label.create");
                }
            }
            if (errors != null && !errors.isEmpty()) {
                model.addAttribute("errors", errors);
                invalid = true;
            }
        }

        if (invalid) {
            Collection<AppDefinition> appDefinitionList = appService.getUnprotectedAppList();
            model.addAttribute("appList", appDefinitionList);
            
            Map<String, String> templateAppList = MarketplaceUtil.getTemplateOptions();
            model.addAttribute("templateAppList", templateAppList);
            
            if ((templateAppId != null && !templateAppId.isEmpty()) || (copyAppId != null && !copyAppId.isEmpty())) {
                try {
                    JSONObject o = new JSONObject();
                    //retrieve config from parameters
                    for (String key : request.getParameterMap().keySet()) {
                        if (key.startsWith("rp_")) {
                            o.put(StringUtil.stripAllHtmlTag(key), StringUtil.stripAllHtmlTag(request.getParameter(key)));
                        }
                    }
                    model.addAttribute("templateConfig", o.toString());
                } catch (Exception e) {
                    //ignore
                }
            }
            
            if (pluginOptions.containsKey(type)) {
                model.addAttribute("type", StringUtil.stripAllHtmlTag(type));
                
                //verify the properties is a proper json format
                try {
                    JSONObject obj = new JSONObject(properties);
                    model.addAttribute("properties", properties);
                } catch (Exception e) {
                    //ignore it
                }
            } else if (templateAppId != null && !templateAppId.isEmpty()) {
                model.addAttribute("type", "template");
                model.addAttribute("templateAppId", StringUtil.stripAllHtmlTag(templateAppId));
                model.addAttribute("tablePrefix", StringUtil.stripAllHtmlTag(tablePrefix));
            } else if (copyAppId != null && !copyAppId.isEmpty()) {
                model.addAttribute("type", "duplicate");
                model.addAttribute("copyAppId", StringUtil.stripAllHtmlTag(copyAppId));
                model.addAttribute("tablePrefix", StringUtil.stripAllHtmlTag(tablePrefix));
            } else {
                model.addAttribute("type", "");
            }
            model.addAttribute("pluginOptions", pluginOptions);
            
            return "console/apps/appCreate";
        } else {
            String appId = StringEscapeUtils.escapeHtml(appDefinition.getId());
            model.addAttribute("appId", appId);
            model.addAttribute("appVersion", appDefinition.getVersion());
            return "console/apps/packageUploadSuccess";
        }
    }

    @RequestMapping({"/json/console/app/list", "/json/console/monitor/app/list"})
    public void consoleAppListJson(Writer writer, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "name", required = false) String name, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {

        Collection<AppDefinition> appDefinitionList = appDefinitionDao.findLatestVersions(null, null, name, sort, desc, start, rows);
        Long count = appDefinitionDao.countLatestVersions(null, null, name);

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        for (AppDefinition appDef : appDefinitionList) {
            Map data = new HashMap();
            data.put("id", appDef.getId());
            data.put("name", appDef.getName());
            data.put("version", appDef.getVersion());
            jsonObject.append("data", data);
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    @RequestMapping("/console/app/(*:appId)/versioning")
    public String consoleAppVersioning(ModelMap map, @RequestParam(value = "appId") String appId) throws JSONException {
        appId = SecurityUtil.validateStringInput(appId);
        AppDefinition appDef = appService.getAppDefinition(appId, null);
        if (appDef == null) {
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath + "/web/desktop/apps";
            
            //make it redirect to app version 0 and show the overlay with all apps.
            String script = "if (parent && parent.PopupDialog !== undefined){parent.PopupDialog.closeDialog();}\n";
            script += "if (parent && parent.AdminBar !== undefined){parent.AdminBar.showQuickOverlay('"+StringUtil.escapeString(url, StringUtil.TYPE_JAVASCIPT)+"');}\n";
            script += "if (parent && parent.CustomBuilder !== undefined){parent.CustomBuilder.renderAppNotExist('"+StringUtil.escapeString(appId, StringUtil.TYPE_JAVASCIPT)+"');}\n";
            
            map.addAttribute("script", script);
            
            return "console/dialogClose";
        }
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        
        return "console/apps/appVersion";
    }

    @RequestMapping("/json/console/app/(*:appId)/version/list")
    public void consoleAppVersionListJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "name", required = false) String name, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException, GitAPIException, URISyntaxException {
        Collection<AppDefinition> appDefList = appDefinitionDao.findVersions(appId, sort, desc, null, null);

        TreeMap<Long, AppDefinition> appDefMap = new TreeMap<>();
        if (!appDefList.isEmpty()) {
            for (AppDefinition appDef: appDefList) {
                if (!AppDevUtil.isGitDisabled()) {
                    File dir = AppDevUtil.fileGetFileObject(appDef, ".", false);
                    if (AppDevUtil.isGitVersionDeleted(dir)) {
                        // version is deleted in remote git repo but exist in database (deleted version in another instance)
                        appDef.setDescription("Git: deleted");
                    } else if (dir != null && dir.isDirectory()) {
                        // database version exist but git version does not (previously disabled git)
                        Collection<File> files = FileUtils.listFiles(dir, new String[]{"json", "xml", "xpdl", "jar"}, true);
                        if (files == null || files.isEmpty()) {
                            appDef.setDescription("Git: not exist");
                        }
                    }
                }
                appDefMap.put(appDef.getVersion(), appDef);
            }
            
            if (!AppDevUtil.isGitDisabled()) {
                // get app versions from Git
                try {
                    AppDefinition appDef = appDefList.iterator().next();
                    List<String> branches = AppDevUtil.getAppGitBranches(appDef);
                    for (String branch: branches) {
                        int versionIndex = branch.lastIndexOf("_");
                        Long version = (versionIndex != -1) ? Long.parseLong(branch.substring(versionIndex + 1)) : null;

                        if (version != null && !appDefMap.containsKey(version)) {
                            AppDefinition tempAppDef = AppDevUtil.createDummyAppDefinition(appId, version);
                            tempAppDef.setDescription("Git: " + branch);
                            appDefMap.put(tempAppDef.getVersion(), tempAppDef);
                        }
                    }
                } catch(Exception e) {
                    LogUtil.error(getClass().getName(), e, e.getMessage());
                }
            }
        }
        // reverse sort versions
        List<AppDefinition> newAppDefList = new ArrayList<>(appDefMap.values());
        Collections.sort(newAppDefList, new Comparator<AppDefinition>() {
            @Override
            public int compare(AppDefinition a1, AppDefinition a2) {
                return a2.getVersion().compareTo(a1.getVersion());
            }
        });
        // handle paging
        int count = newAppDefList.size();
        if (start != null && start >= 0 && rows != null && rows > 0) {
            int end = start + rows;
            if (end > count) {
                end = count;
            }
            newAppDefList = newAppDefList.subList(start, end);
        }        
        
        // generate JSON output
        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        if (newAppDefList != null && newAppDefList.size() > 0) {
            for (AppDefinition appDef : newAppDefList) {
                Map data = new HashMap();
                data.put("version", appDef.getVersion().toString());
                data.put("published", (appDef.isPublished()) ? "<span class=\"tick\"></span>" : "");
                data.put("dateCreated", TimeZoneUtil.convertToTimeZone(appDef.getDateCreated(), null, AppUtil.getAppDateFormat()));
                data.put("dateModified", TimeZoneUtil.convertToTimeZone(appDef.getDateModified(), null, AppUtil.getAppDateFormat()));
                data.put("description", StringUtil.escapeString(appDef.getDescription(), StringUtil.TYPE_NL2BR));
                jsonObject.append("data", data);
            }
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    // Not @Transactional: the service is the transaction boundary, so a failed import is rolled
    // back there and reported here instead of failing this method's commit
    @RequestMapping(value = "/console/app/(*:appId)/version/new", method = RequestMethod.POST)
    public void consoleAppCreate(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) Long version)  throws IOException, JSONException {
        JSONObject jsonObject = new JSONObject();
        try {
            AppDefinition appDef = appService.createNewAppDefinitionVersion(appId, version);
            if (appDef != null) {
                jsonObject.put("appId", appDef.getAppId());
                jsonObject.put("appVersion", appDef.getVersion().toString());
            } else {
                // the service logged the failure
                jsonObject.put("error", ResourceBundleUtil.getMessage("general.error.error500"));
            }
        } catch (ImportAppException e) {
            // the new version was rolled back; the message names the definition or table that failed
            jsonObject.put("error", e.getMessage());
        }

        AppUtil.writeJson(writer, jsonObject, null);
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/publish", method = RequestMethod.POST)
    @Transactional
    public String consoleAppPublish(@RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, HttpServletResponse response) throws IOException {
        AppDefinition appDef = appService.publishApp(appId, version);
        response.getWriter().write("{\"status\":" + (appDef != null) + "}");
        response.setStatus(HttpServletResponse.SC_OK);
        return null;
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/rename/(*:name)", method = RequestMethod.POST)
    @Transactional
    public String consoleAppRename(@RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "name") String name) {
        //Rename app
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        if (appDef != null) {
            appDef.setName(name);
            appDefinitionDao.merge(appDef);
        }

        return "console/apps/dialogClose";
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/note")
    public String consoleAppNote(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        appId = SecurityUtil.validateStringInput(appId);
        version = SecurityUtil.validateStringInput(version);
        
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appDefinition", appDef);
        map.addAttribute("saved", "");
        
        return "console/apps/note";
    }
    
    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/note/submit", method = RequestMethod.POST)
    @Transactional
    public String consoleAppNoteSubmit(ModelMap map, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "description") String description) {
        appId = SecurityUtil.validateStringInput(appId);
        version = SecurityUtil.validateStringInput(version);

        //Rename app
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        if (appDef != null) {
            appDef.setDescription(description);
            appDefinitionDao.merge(appDef);
        }
        map.addAttribute("appDefinition", appDef);
        map.addAttribute("saved", "true");

        return "console/apps/note";
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/unpublish", method = RequestMethod.POST)
    @Transactional
    public String consoleAppUnpublish(@RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version) {
        appService.unpublishApp(appId);
        return "console/apps/dialogClose";
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/delete", method = RequestMethod.POST)
    public String consoleAppDelete(@RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version) {
        Long appVersion;
        if (AppDefinition.VERSION_LATEST.equals(version)) {
            appVersion = appDefinitionDao.getLatestVersion(appId);
        } else {
            appVersion = Long.parseLong(version);
        }
        appService.deleteAppDefinitionVersion(appId, appVersion);
        return "console/apps/dialogClose";
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/tagging")
    public void consoleAppTaggingJson(HttpServletRequest request, HttpServletResponse response, Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(required = false) String version, @RequestParam(required = false) String patch) throws IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        String json = "";
        if ("post".equalsIgnoreCase(request.getMethod())) {
            try {
                json = TaggingUtil.updateDefinitionWithPatch(appDef, patch);
            } catch (TaggingUtil.PatchRejectedException e) {
                response.sendError(HttpServletResponse.SC_BAD_REQUEST, "Invalid tagging patch");
                return;
            }
        } else {
            json = TaggingUtil.getDefinition(appDef);
        }
        
        writer.write(json);
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/exportconfig")
    public String consoleAppExportConfig(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        
        Collection<String> tableNameList = formDefinitionDao.getTableNameList(appDef);
        map.addAttribute("tableNameList", tableNameList);
        
        Collection<Group> userGroups = appService.getAppUserGroups(appDef);
        map.addAttribute("userGroups", userGroups);

        map.addAttribute("exportFormDataAllowed", AppDevUtil.isExportFormDataAllowedForCurrentUser(appDef));

        StringBuilder sb = new StringBuilder();
        
        //handle AppImportExportAwarePlugin
        Collection<Plugin> plugins = pluginManager.list(AppImportExportAwarePlugin.class);
        for (Plugin plugin : plugins) {
            if (plugin instanceof AppImportExportAwarePlugin) {
                String html = ((AppImportExportAwarePlugin) plugin).exportAppConfigHtml();
                if (html != null && !html.isEmpty()) {
                    sb.append(html).append("\n");
                }
            }
        }
        
        map.put("pluginExportConfig", sb.toString());

        return "console/apps/exportConfig";
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/export")
    public ModelAndView consoleAppExport(HttpServletRequest request, HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version) throws IOException {
        ServletOutputStream output = null;
        try {
            // verify app
            AppDefinition appDef = appService.getAppDefinition(appId, version);
            if (appDef == null) {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
                return null;
            }

            // the Export App popup only offers form data to permitted users, so a request for it
            // from anyone else is a direct URL attempt: refuse the whole export and record it,
            // rather than silently returning the app without the requested data
            if (AppDevUtil.isExportFormDataRequestRefused(request, appDef, getClass().getName(), "consoleAppExport")) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                return new ModelAndView("console/apps/exportFormDataDenied");
            }

            // determine output filename
            SimpleDateFormat sdf = new SimpleDateFormat("yyyyMMddHHmmss");
            String timestamp = sdf.format(new Date());
            String filename = APP_ZIP_PREFIX + appDef.getId() + "-" + appDef.getVersion() + "-" + timestamp + ".jwa";

            // set response headers
            response.setContentType("application/zip");
            response.addHeader("Content-Disposition", "inline; filename=" + filename);
            output = response.getOutputStream();

            // export app
            appService.exportApp(appDef.getId(), appDef.getVersion().toString(), output);

        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            if (output != null) {
                output.flush();
            }
        }
        // the zip has been written to the response, so there is no view to render
        return null;
    }

    /**
     * Shows the refused-export page for exports refused by endpoints that cannot render it
     * themselves, such as the governance JSON API, whose responses JsonResponseFilter turns into
     * JSON. The refusal and its audit entry happen at the redirecting endpoint, not here.
     */
    @RequestMapping("/console/app/(*:appId)/(~:version)/export/denied")
    public String consoleAppExportDenied(HttpServletResponse response) {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        return "console/apps/exportFormDataDenied";
    }

    @RequestMapping("/console/app/import")
    public String consoleAppImport(ModelMap map) {
        
        StringBuilder sb = new StringBuilder();
        
        //handle AppImportExportAwarePlugin
        Collection<Plugin> plugins = pluginManager.list(AppImportExportAwarePlugin.class);
        for (Plugin plugin : plugins) {
            if (plugin instanceof AppImportExportAwarePlugin) {
                String html = ((AppImportExportAwarePlugin) plugin).importAppConfigHtml();
                if (html != null && !html.isEmpty()) {
                    sb.append(html).append("\n");
                }
            }
        }
        
        map.put("pluginImportConfig", sb.toString());
        
        return "console/apps/import";
    }

    @RequestMapping(value = "/console/app/import/submit", method = RequestMethod.POST)
    public String consoleAppImportSubmit(ModelMap map, HttpServletRequest request) throws IOException {
        Collection<String> errors = new ArrayList<String>();
        
        MultipartFile appZip = null;
        
        try {
            appZip = FileStore.getFile("appZip");
        } catch (FileLimitException e) {
            errors.add(ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()}));
        }
        
        AppDefinition appDef = null;
        String currentUser = WorkflowUtil.getCurrentUsername();  // Get the current user's username
        try {
            if (appZip != null) {
                byte[] bytes = appZip.getBytes();
                if (appService.isGitSrcZip(bytes)) {
                    appDef = appService.importAppDefFromGitSrc(bytes);
                } else {
                    appDef = appService.importApp(bytes);
                }

                // Only set createdBy if appDef is successfully created
                if (appDef != null) {
                    appDef.setCreatedBy(currentUser);
                    appDefinitionDao.saveOrUpdate(appDef); // Explicitly save the updated object
                }
            }
        } catch (ImportAppException e) {
            errors.add(e.getMessage());
            LogUtil.error(getClass().getName(), e, "Unable to import app");
        }

        if (appDef == null || !errors.isEmpty()) {
            map.addAttribute("error", true);
            map.addAttribute("errorList", errors);
            return "console/apps/import";
        } else {
            String appId = appDef.getAppId();
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath + "/web/console/app/" + appId + "/builders";
            map.addAttribute("url", url);
            map.addAttribute("appId", appId);
            map.addAttribute("appVersion", appDef.getVersion());
            map.addAttribute("isPublished", appDef.isPublished());

            if (!AppDevUtil.isGitDisabled()) {
                // enable synchronous commit to ensure app's git folder is properly initialised
                request.setAttribute(GitRequestFilter.REQUEST_ATTRIBUTE_ENABLE_SYNCHRONOUS_COMMIT, true);
            }
            return "console/apps/packageUploadSuccess";
        }
    }

    @RequestMapping({"/console/app/(*:appId)/(~:version)/package/xpdl", "/json/console/app/(*:appId)/(~:version)/package/xpdl"})
    public void getPackageXpdl(Writer writer, HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version) throws IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        if (appDef == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        
        response.setContentType("application/xml; charset=utf-8");
        PackageDefinition packageDef = appDef.getPackageDefinition();
        if (packageDef != null) {
            byte[] content = workflowManager.getPackageContent(packageDef.getId(), packageDef.getVersion().toString());
            String xpdl = new String(content, "UTF-8");
            writer.write(xpdl);
        } else {
            // read default xpdl
            InputStream input = null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try {
                // get resource input stream
                String url = "/org/joget/apps/app/model/default.xpdl";
                input = pluginManager.getPluginResource(DefaultFormBinder.class.getName(), url);
                if (input != null) {
                    // write output
                    byte[] bbuf = new byte[65536];
                    int length = 0;
                    while ((input != null) && ((length = input.read(bbuf)) != -1)) {
                        out.write(bbuf, 0, length);
                    }
                    // form xpdl
                    String xpdl = new String(out.toByteArray(), "UTF-8");

                    // replace package ID and name
                    xpdl = xpdl.replace("${packageId}", StringUtil.escapeString(appDef.getId(), StringUtil.TYPE_XML, null));
                    xpdl = xpdl.replace("${packageName}", StringUtil.escapeString(appDef.getName(), StringUtil.TYPE_XML, null));
                    writer.write(xpdl);
                }
            } finally {
                if (input != null) {
                    input.close();
                }
            }
        }
    }

    @RequestMapping(value = "/json/console/app/(*:appId)/(~:version)/package/deploy", method = RequestMethod.POST)
    public void consolePackageDeploy(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, HttpServletRequest request) throws JSONException, IOException {
        String error = null;
        
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        MultipartFile packageXpdl = null;
        
        try {
            packageXpdl = FileStore.getFile("packageXpdl");
        } catch (FileLimitException e) {
            error = ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()});
        }
        JSONObject jsonObject = new JSONObject();

        // TODO: authenticate user
        boolean authenticated = !workflowUserManager.isCurrentUserAnonymous();

        if (authenticated) {
            if (error == null && packageXpdl != null) {
                try {
                    // deploy package
                    appService.deployWorkflowPackage(appId, version, packageXpdl.getBytes(), true);

                    jsonObject.accumulate("status", "complete");
                } catch (Exception e) {
                    jsonObject.accumulate("errorMsg", e.getMessage().replace(":", ""));
                }
            } else {
                jsonObject.accumulate("errorMsg", error);
            }
        } else {
            jsonObject.accumulate("errorMsg", "unauthenticated");
        }
        AppUtil.writeJson(writer, jsonObject, null);
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/package/upload")
    public String consolePackageUpload(ModelMap map, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        return "console/apps/packageUpload";
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/package/upload/submit", method = RequestMethod.POST)
    public String consolePackageUploadSubmit(ModelMap map, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, HttpServletRequest request) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        MultipartFile packageXpdl = null;
        String error = null;
        String xpdlJson = "";
        
        try {
            packageXpdl = FileStore.getFile("packageXpdl");
        } catch (FileLimitException e) {
            error = ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()});
        }
        
        if (packageXpdl == null || packageXpdl.isEmpty()) {
            error = "Package XPDL is empty";
        } else {
            try {
                xpdlJson = AppUtil.xmlToJson(new String(packageXpdl.getBytes(), "UTF-8"));
            } catch (AppUtil.XpdlTooLargeException e) {
                error = e.getMessage();
                LogUtil.warn(getClass().getName(), "Rejected the uploaded package XPDL of " + appDef.getAppId() + " v" + appDef.getVersion() + ": " + e.getDetail());
            } catch (Exception e) {
                error = e.getMessage();
            }
        }
        
        //close popup dialog & update the process design in process builder
        if ((xpdlJson != null && !xpdlJson.isEmpty()) && (error == null || error.isEmpty())) {
            map.addAttribute("script", "parent.JPopup.hide(\"uploadXpdlDialog\");parent.ProcessBuilder.updateJsonFromUploadedXpdl(\""+StringUtil.escapeString(xpdlJson, StringUtil.TYPE_JAVASCIPT, null)+"\");");
        } else {
            map.addAttribute("script", "parent.JPopup.hide(\"uploadXpdlDialog\");parent.UI.alert(\""+StringUtil.escapeString(error, StringUtil.TYPE_JAVASCIPT, null)+"\");");
        }
        
        return "console/apps/dialogClose";
    }

    @RequestMapping({"/console/app/(*:appId)/(~:version)/processes", "/console/app/(*:appId)/(~:version)/processes/(*:processDefId)"})
    public String consoleProcessView(ModelMap map, @RequestParam("appId") String appId, @RequestParam(value = "processDefId", required = false) String processDefId, @RequestParam(value = "version", required = false) String version) {
        String result = checkVersionExist(map, appId, version);
        if (result != null) {
            return result;
        }

        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        //for launching workflow designer
        User user = workflowUserManager.getCurrentUser();
        map.addAttribute("username", (user != null)?user.getUsername():WorkflowUserManager.ROLE_ANONYMOUS);

        WorkflowProcess process = null;
        boolean processFound = false;
        Collection<WorkflowProcess> processList = null;
        PackageDefinition packageDefinition = appDef.getPackageDefinition();
        if (packageDefinition != null) {
            Long packageVersion = packageDefinition.getVersion();
            processList = workflowManager.getProcessList(appId, packageVersion.toString());
            if (processDefId != null && processDefId.trim().length() > 0) {
                // find matching process by definition (without version)
                for (WorkflowProcess wp : processList) {
                    String processIdWithoutVersion = WorkflowUtil.getProcessDefIdWithoutVersion(wp.getId());
                    if (processIdWithoutVersion.equals(processDefId) && wp.getVersion().equals(packageVersion.toString())) {
                        process = wp;
                        processDefId = wp.getId();
                        processFound = true;
                        break;
                    }
                }
            }
        }
        checkAppPublishedVersion(appDef);
        map.clear();
        if (!processFound) {
            return "redirect:/web/console/app/" + appDef.getId() + "/" + appDef.getVersion() + "/process/builder";
        } 
        return "redirect:/web/console/app/" + appDef.getId() + "/" + appDef.getVersion() + "/process/builder#" + process.getIdWithoutVersion();
    }

    protected String getActivityNameForParticipantMapping(String processDefId, String activityDefId) {
        String activity = "Previous Activity";

        if (activityDefId != null && activityDefId.trim().length() > 0) {
            if (WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS.equals(activityDefId)) {
                activity = "Run Process";
            } else {
                WorkflowActivity wa = workflowManager.getProcessActivityDefinition(processDefId, activityDefId);
                if (wa != null) {
                    activity = wa.getName();
                }
            }
        }

        return activity;
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/datalists")
    public String consoleDatalistList(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        String result = checkVersionExist(map, appId, version);
        if (result != null) {
            return result;
        }

        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        return "console/apps/datalistList";
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/datalist/create")
    public String consoleDatalistCreate(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        DatalistDefinition datalistDefinition = new DatalistDefinition();
        map.addAttribute("datalistDefinition", datalistDefinition);
        
        Collection<AppDefinition> appDefinitionList = appService.getUnprotectedAppList();
        map.addAttribute("appList", appDefinitionList);
        
        return "console/apps/datalistCreate";
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/datalist/submit/(*:action)", method = RequestMethod.POST)
    public String consoleDatalistSubmit(ModelMap map, @RequestParam("action") String action, @RequestParam String appId, @RequestParam(required = false) String version, @ModelAttribute("datalistDefinition") DatalistDefinition datalistDefinition, BindingResult result, @RequestParam(value = "copyAppId", required = false) String copyAppId, @RequestParam(value = "copyListId", required = false) String copyListId) {
        DatalistDefinition copy = null;
        if (copyAppId != null && !copyAppId.isEmpty() && copyListId != null && !copyListId.isEmpty()) {
            Long copyVersion = appService.getPublishedVersion(copyAppId);
            AppDefinition copyAppDef = appService.getAppDefinition(copyAppId, (copyVersion != null)?copyVersion.toString():null);
            copy = datalistDefinitionDao.loadById(copyListId, copyAppDef);
        }
        
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        // validation
        validator.validate(datalistDefinition, result);
        datalistDefinition.setAppDefinition(appDef);

        boolean invalid = result.hasErrors();
        if (!invalid) {
            // check error
            Collection<String> errors = new ArrayList<String>();

            // check exist
            if (datalistDefinitionDao.loadById(datalistDefinition.getId(), appDef) != null) {
                errors.add("console.datalist.error.label.exists");
            } else {
                String json = JsonUtil.generateDefaultList(datalistDefinition.getId(), datalistDefinition, copy);
                datalistDefinition.setJson(json);
                invalid = !datalistDefinitionDao.add(datalistDefinition);
            }

            if (!errors.isEmpty()) {
                map.addAttribute("errors", errors);
                invalid = true;
            }
        }

        map.addAttribute("datalistDefinition", datalistDefinition);

        if (invalid) {
            Collection<AppDefinition> appDefinitionList = appService.getUnprotectedAppList();
            map.addAttribute("appList", appDefinitionList);
        
            return "console/apps/datalistCreate";
        } else {
            return "console/apps/datalistSaved";
        }
    }

    @RequestMapping("/json/console/app/(*:appId)/(~:version)/datalist/list")
    public void consoleDatalistListJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "filter", required = false) String filterString, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        Collection<DatalistDefinition> datalistDefinitionList = null;
        Long count = null;

        if (appDef != null) {
            datalistDefinitionList = datalistDefinitionDao.getDatalistDefinitionList(filterString, appDef, sort, desc, start, rows);
            count = datalistDefinitionDao.getDatalistDefinitionListCount(filterString, appDef);
        }

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        if (datalistDefinitionList != null && datalistDefinitionList.size() > 0) {
            for (DatalistDefinition datalistDefinition : datalistDefinitionList) {
                Map data = new HashMap();
                data.put("id", datalistDefinition.getId());
                data.put("name", datalistDefinition.getName());
                data.put("description", datalistDefinition.getDescription());
                data.put("dateCreated", TimeZoneUtil.convertToTimeZone(datalistDefinition.getDateCreated(), null, AppUtil.getAppDateFormat()));
                data.put("dateModified", TimeZoneUtil.convertToTimeZone(datalistDefinition.getDateModified(), null, AppUtil.getAppDateFormat()));
                jsonObject.append("data", data);
            }
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/datalist/delete", method = RequestMethod.POST)
    public String consoleDatalistDelete(@RequestParam(value = "ids") String ids, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            datalistDefinitionDao.delete(id, appDef);
        }
        return "console/dialogClose";
    }

    @RequestMapping("/json/console/app/(*:appId)/(~:version)/datalist/options")
    public void consoleDatalistOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "name", required = false) String name, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows, @RequestParam(value = "customAppId", required = false) String customAppId) throws IOException, JSONException {

        Collection<DatalistDefinition> datalistDefinitionList = null;

        if (sort == null) {
            sort = "name";
            desc = false;
        }
        AppDefinition appDef = null;
        if (customAppId != null && !customAppId.isEmpty()) {
            appDef = appService.getPublishedAppDefinition(customAppId);
        } else {
            if (version == null || version.isEmpty()) {
                Long appVersion = appService.getPublishedVersion(appId);
                if (appVersion != null) {
                    version = appVersion.toString();
                }
            }
            appDef = appService.getAppDefinition(appId, version);
        }
        if (appDef != null) {
            datalistDefinitionList = datalistDefinitionDao.getDatalistDefinitionList(null, appDef, sort, desc, start, rows);
        } else {
            datalistDefinitionList = new ArrayList<DatalistDefinition>();
        }

        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        for (DatalistDefinition datalistDef : datalistDefinitionList) {
            Map data = new HashMap();
            data.put("value", datalistDef.getId());
            data.put("label", datalistDef.getName());
            jsonArray.put(data);
        }
        AppUtil.writeJson(writer, jsonArray, callback);
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/userviews")
    public String consoleUserviewList(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        String result = checkVersionExist(map, appId, version);
        if (result != null) {
            return result;
        }

        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        return "console/apps/userviewList";
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/userview/create")
    public String consoleUserviewCreate(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        UserviewDefinition userviewDefinition = new UserviewDefinition();
        map.addAttribute("userviewDefinition", userviewDefinition);
        
        Collection<AppDefinition> appDefinitionList = appService.getUnprotectedAppList();
        map.addAttribute("appList", appDefinitionList);
        
        return "console/apps/userviewCreate";
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/userview/submit/(*:action)", method = RequestMethod.POST)
    public String consoleUserviewSubmit(ModelMap map, @RequestParam("action") String action, @RequestParam String appId, @RequestParam(required = false) String version, @ModelAttribute("userviewDefinition") UserviewDefinition userviewDefinition, BindingResult result, @RequestParam(value = "copyAppId", required = false) String copyAppId, @RequestParam(value = "copyUserviewId", required = false) String copyUserviewId) {
        UserviewDefinition copy = null;
        if (copyAppId != null && !copyAppId.isEmpty() && copyUserviewId != null && !copyUserviewId.isEmpty()) {
            Long copyVersion = appService.getPublishedVersion(copyAppId);
            AppDefinition copyAppDef = appService.getAppDefinition(copyAppId, (copyVersion != null)?copyVersion.toString():null);
            copy = userviewDefinitionDao.loadById(copyUserviewId, copyAppDef);
            if (copy != null) {
                copy = userviewService.combinedUserviewDefinition(copy, true);
            }
        }
        
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        // validation
        validator.validate(userviewDefinition, result);
        userviewDefinition.setAppDefinition(appDef);

        boolean invalid = result.hasErrors();
        if (!invalid) {
            // check error
            Collection<String> errors = new ArrayList<String>();

            // check exist
            if (userviewDefinitionDao.loadById(userviewDefinition.getId(), appDef) != null) {
                errors.add("console.userview.error.label.exists");
            } else {
                String json = GeneratorUtil.createNewUserviewJson(userviewDefinition.getId(), userviewDefinition.getName(), userviewDefinition.getDescription(), copy, appDef);
                userviewDefinition.setJson(json);
                invalid = !userviewDefinitionDao.add(userviewDefinition);
            }

            if (!errors.isEmpty()) {
                map.addAttribute("errors", errors);
                invalid = true;
            }
        }

        map.addAttribute("userviewDefinition", userviewDefinition);

        if (invalid) {
            Collection<AppDefinition> appDefinitionList = appService.getUnprotectedAppList();
            map.addAttribute("appList", appDefinitionList);
        
            return "console/apps/userviewCreate";
        } else {
            return "console/apps/userviewSaved";
        }
    }

    @RequestMapping("/json/console/app/(*:appId)/(~:version)/userview/list")
    public void consoleUserviewListJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "filter", required = false) String filterString, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        Collection<UserviewDefinition> userviewDefinitionList = null;
        Long count = null;

        if (appDef != null) {
            userviewDefinitionList = userviewDefinitionDao.getUserviewDefinitionList(filterString, appDef, sort, desc, start, rows);
            count = userviewDefinitionDao.getUserviewDefinitionListCount(filterString, appDef);
        }

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        if (userviewDefinitionList != null && userviewDefinitionList.size() > 0) {
            for (UserviewDefinition userviewDefinition : userviewDefinitionList) {
                Map data = new HashMap();
                data.put("id", userviewDefinition.getId());
                data.put("name", userviewDefinition.getName());
                data.put("description", userviewDefinition.getDescription());
                data.put("dateCreated", TimeZoneUtil.convertToTimeZone(userviewDefinition.getDateCreated(), null, AppUtil.getAppDateFormat()));
                data.put("dateModified", TimeZoneUtil.convertToTimeZone(userviewDefinition.getDateModified(), null, AppUtil.getAppDateFormat()));
                jsonObject.append("data", data);
            }
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/userview/delete", method = RequestMethod.POST)
    public String consoleUserviewDelete(@RequestParam(value = "ids") String ids, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            userviewDefinitionDao.delete(id, appDef);
        }
        return "console/dialogClose";
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/userview/options")
    public void consoleUserviewOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "name", required = false) String name, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows, @RequestParam(value = "customAppId", required = false) String customAppId) throws IOException, JSONException {

        Collection<UserviewDefinition> userviewDefinitionList = null;

        if (sort == null) {
            sort = "name";
            desc = false;
        }
        AppDefinition appDef = null;
        if (customAppId != null && !customAppId.isEmpty()) {
            appDef = appService.getPublishedAppDefinition(customAppId);
        } else {
            if (version == null || version.isEmpty()) {
                Long appVersion = appService.getPublishedVersion(appId);
                if (appVersion != null) {
                    version = appVersion.toString();
                }
            }
            appDef = appService.getAppDefinition(appId, version);
        }
        if (appDef != null) {
            userviewDefinitionList = userviewDefinitionDao.getUserviewDefinitionList(null, appDef, sort, desc, start, rows);
        } else {
            userviewDefinitionList = new ArrayList<UserviewDefinition>();
        }

        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        for (UserviewDefinition userviewDef : userviewDefinitionList) {
            Map data = new HashMap();
            data.put("value", userviewDef.getId());
            data.put("label", userviewDef.getName());
            jsonArray.put(data);
        }
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/properties")
    public String consoleProperties(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        String result = checkVersionExist(map, appId, version);
        boolean protectedReadonly = false;
        if (result != null) {
            protectedReadonly = result.contains("status=invalidLicensor");
            if (!protectedReadonly) {
                return result;
            }
        }

        AppDefinition appDef = appService.getAppDefinition(appId, version);
        checkAppPublishedVersion(appDef);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        map.addAttribute("protectedReadonly", protectedReadonly);
        
        return "console/apps/properties";
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/envVariable")
    public String consoleEnvVariable(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        String result = checkVersionExist(map, appId, version);
        boolean protectedReadonly = false;
        if (result != null) {
            protectedReadonly = result.contains("status=invalidLicensor");
            if (!protectedReadonly) {
                return result;
            }
        }

        AppDefinition appDef = appService.getAppDefinition(appId, version);
        checkAppPublishedVersion(appDef);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        map.addAttribute("protectedReadonly", protectedReadonly);
        
        return "console/apps/envVariable";
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/resources")
    public String consoleResources(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        String result = checkVersionExist(map, appId, version);
        boolean protectedReadonly = false;
        if (result != null) {
            protectedReadonly = result.contains("status=invalidLicensor");
            if (!protectedReadonly) {
                return result;
            }
        }

        AppDefinition appDef = appService.getAppDefinition(appId, version);
        checkAppPublishedVersion(appDef);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        map.addAttribute("protectedReadonly", protectedReadonly);
        
        return "console/apps/resources";
    }
    
    @Transactional
    @RequestMapping(value = "/json/console/app/(*:appId)/(~:version)/message/submit", method = RequestMethod.POST)
    public void consoleAppMessageJsonSubmit(HttpServletResponse response, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam String data, @RequestParam String locale) throws IOException {
        try {
            AppDefinition appDef = appService.getAppDefinition(appId, version);

            JSONArray array = new JSONArray(data);
            Map<String,String> changes = new LinkedHashMap<String,String>(array.length());
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = (JSONObject) array.get(i);
                String key = obj.optString("key", "");
                String value = obj.isNull("value") ? "" : obj.optString("value", "");
                if (key != null && !key.isEmpty()) {
                    changes.put(key, value);
                }
            }
            messageDao.batchedBulkChange(appDef, locale, changes);
        } catch (Exception e) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, e.getLocalizedMessage());
        }
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/message/keys")
    public void consoleMessageListJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        Collection<String> messageKeys = null;
        if (appDef != null) {
            messageKeys = messageDao.getKeyList(appDef);
        }

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", messageKeys);

        AppUtil.writeJson(writer, jsonObject, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/message/list")
    public void consoleMessageListJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "filter", required = false) String filterString, @RequestParam(value = "locale", required = false) String locale, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        Collection<Message> messageList = null;
        Long count = null;

        if (locale != null && locale.trim().isEmpty()) {
            locale = null;
        }

        if (appDef != null) {
            messageList = messageDao.getMessageList(filterString, locale, appDef, sort, desc, start, rows);
            count = messageDao.getMessageListCount(filterString, locale, appDef);
        }

        JSONObject jsonObject = new JSONObject();
        JSONArray jsonArray = new JSONArray();
        if (messageList != null && messageList.size() > 0) {
            for (Message message : messageList) {
                Map data = new HashMap();
                data.put("id", message.getId());
                data.put("messageKey", message.getMessageKey());
                data.put("locale", message.getLocale());
                data.put("message", message.getMessage());
                jsonArray.put(data);
            }
        }
        jsonObject.put("data", jsonArray);
        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/message/delete", method = RequestMethod.POST)
    public String consoleAppMessageDelete(@RequestParam(value = "ids") String ids, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            messageDao.delete(id, appDef);
        }
        return "console/apps/dialogClose";
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/message/generatepo")
    public String consoleAppMessageGeneratePO(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        map.addAttribute("localeList", getSortedLocalList());
        map.addAttribute("locale", AppUtil.getAppLocale());

        return "console/apps/messageGeneratePO";
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/message/generatepo/download")
    public void consoleAppMessageGeneratePODownload(HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "locale", required = false) String locale) throws IOException {
        ServletOutputStream output = null;
        try {
            // verify app
            AppDefinition appDef = appService.getAppDefinition(appId, version);
            if (appDef == null) {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
                return;
            }
            // validate locale input
            locale = SecurityUtil.validateStringInput(locale);
            
            // determine output filename
            String filename = appDef.getId() + "_" + appDef.getVersion() + "_" + locale + ".po";

            // set response headers
            response.setContentType("text/plain; charset=utf-8");
            response.addHeader("Content-Disposition", "attachment; filename=" + filename);
            output = response.getOutputStream();

            appService.generatePO(appDef.getId(), appDef.getVersion().toString(), locale, output);
        } catch (Exception ex) {
            LogUtil.error(getClass().getName(), ex, "");
        } finally {
            if (output != null) {
                output.flush();
            }
        }
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/message/importpo")
    public String consoleAppMessageImportPO(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam(required = false) String containerId, @RequestParam(required = false) String columnId, @RequestParam(required = false) String lang) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        map.addAttribute("containerId", containerId);
        map.addAttribute("columnId", columnId);
        map.addAttribute("lang", lang);
        
        return "console/apps/messageImportPO";
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/message/importpo/submit", method = RequestMethod.POST)
    public String consoleAppMessageInportPOUpload(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam(required = false) String containerId, @RequestParam(required = false) String columnId, @RequestParam(required = false) String lang) throws Exception {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        Setting setting = setupManager.getSettingByProperty("systemLocale");
        String systemLocale = (setting != null) ? setting.getValue() : null;
        if (systemLocale == null || systemLocale.equalsIgnoreCase("")) {
            systemLocale = "en_US";
        }
        
        String errorMsg = null;
        
        MultipartFile multiPartfile = null;
        
        try {
            multiPartfile = FileStore.getFile("localeFile");
        } catch (FileLimitException e) {
            errorMsg = ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()});
        }

        if (multiPartfile != null) {
            try {
                lang = appService.importPOAndReturnLocale(appId, version, systemLocale, multiPartfile);
            } catch (IOException e) {
                errorMsg = ResourceBundleUtil.getMessage("console.app.message.import.po.error.invalidPoFile");
            }
        }
        
        if (errorMsg != null) {
            map.addAttribute("appId", appDef.getId());
            map.addAttribute("appVersion", appDef.getVersion());
            map.addAttribute("appDefinition", appDef);
            map.addAttribute("errorMessage", errorMsg);
            map.addAttribute("containerId", containerId);
            map.addAttribute("columnId", columnId);
            map.addAttribute("lang", lang);
            
            return "console/apps/messageImportPO";
        }
        if (containerId != null && columnId != null && lang != null) {
            map.addAttribute("script", "parent.JPopup.hide(\"importPoDialog\");parent.I18nEditor.loadLocale(\"#"+StringUtil.escapeString(containerId, StringUtil.TYPE_JAVASCIPT, null)+"\", \""+StringUtil.escapeString(lang, StringUtil.TYPE_JAVASCIPT, null)+"\", \""+StringUtil.escapeString(columnId, StringUtil.TYPE_JAVASCIPT, null)+"\");");
        } else {
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath + "/web/console/app/" + appDef.getId() + "/" + appDef.getVersion() + "/message";
            map.addAttribute("url", url);
        }
        return "console/apps/dialogClose";
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/envVariable/create")
    public String consoleAppEnvVariableCreate(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        map.addAttribute("environmentVariable", new EnvironmentVariable());
        return "console/apps/envVariableCreate";
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/envVariable/edit/(*:id)")
    public String consoleAppEnvVariableEdit(HttpServletResponse response, ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam("id") String id) throws IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        EnvironmentVariable environmentVariable = environmentVariableDao.loadById(id, appDef);
        if (environmentVariable == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }
        
        map.addAttribute("environmentVariable", environmentVariable);
        return "console/apps/envVariableEdit";
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/envVariable/submit/(*:action)", method = RequestMethod.POST)
    public String consoleAppEnvVariableSubmit(HttpServletResponse response, ModelMap map, @RequestParam("action") String action, @RequestParam String appId, @RequestParam(required = false) String version, @ModelAttribute("environmentVariable") EnvironmentVariable environmentVariable, BindingResult result) throws IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        // validation
        validator.validate(environmentVariable, result);
        environmentVariable.setAppDefinition(appDef);

        boolean invalid = result.hasErrors();
        if (!invalid) {
            // check error
            Collection<String> errors = new ArrayList<String>();

            if ("create".equals(action)) {
                // check exist
                if (environmentVariableDao.loadById(environmentVariable.getId(), appDef) != null) {
                    errors.add("console.app.envVariable.error.label.exists");
                } else {
                    invalid = !environmentVariableDao.add(environmentVariable);
                }
            } else {
                EnvironmentVariable o = environmentVariableDao.loadById(environmentVariable.getId(), appDef);
                
                if (o == null) {
                    response.sendError(HttpServletResponse.SC_NOT_FOUND);
                    return null;
                }
                
                o.setRemarks(environmentVariable.getRemarks());
                o.setValue(environmentVariable.getValue());
                invalid = !environmentVariableDao.update(o);
            }

            if (!errors.isEmpty()) {
                map.addAttribute("errors", errors);
                invalid = true;
            }
        }

        if (invalid) {
            map.addAttribute("environmentVariable", environmentVariable);
            if ("create".equals(action)) {
                return "console/apps/envVariableCreate";
            } else {
                return "console/apps/envVariableEdit";
            }
        } else {
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath + "/web/console/app/" + appDef.getId() + "/" + appDef.getVersion() + "/envVariable";
            map.addAttribute("url", url);
            return "console/apps/dialogClose";
        }
    }

    @RequestMapping("/json/console/app/(*:appId)/(~:version)/envVariable/list")
    public void consoleEnvVariableListJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "filter", required = false) String filterString, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        Collection<EnvironmentVariable> environmentVariableList = null;
        Long count = null;

        if (appDef != null) {
            environmentVariableList = environmentVariableDao.getEnvironmentVariableList(filterString, appDef, sort, desc, start, rows);
            count = environmentVariableDao.getEnvironmentVariableListCount(filterString, appDef);
        }

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        if (environmentVariableList != null && environmentVariableList.size() > 0) {
            for (EnvironmentVariable environmentVariable : environmentVariableList) {
                Map data = new HashMap();
                data.put("id", environmentVariable.getId());
                data.put("value", environmentVariable.getValue());
                data.put("remarks", environmentVariable.getRemarks());
                jsonObject.append("data", data);
            }
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/envVariable/delete", method = RequestMethod.POST)
    public String consoleAppEnvVariableDelete(@RequestParam(value = "ids") String ids, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            environmentVariableDao.delete(id, appDef);
        }
        return "console/apps/dialogClose";
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/resource/create")
    public String consoleAppResourceCreate(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        return "console/apps/appResourceCreate";
    }
    
    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/resource/submit", method = RequestMethod.POST)
    public String consoleAppResourceSubmit(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        Collection<String> errors = new ArrayList<String>();
        
        MultipartFile[] files = null;

        try {
            files = FileStore.getFiles("file");
        } catch (FileLimitException e) {
            errors.add(ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()}));
        }

        if (files == null || files.length == 0 || !errors.isEmpty()) {
            map.addAttribute("errors", errors);
            return "console/apps/appResourceCreate";
        }

        for (MultipartFile file : files) {
            if (file != null) {
                //store file
                AppResourceUtil.storeFile(appDef, file, false);
            }
        }

        String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
        String url = contextPath + "/web/console/app/" + appDef.getId() + "/" + appDef.getVersion() + "/resources";
        map.addAttribute("url", url);
        return "console/apps/dialogClose";
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/resource/permission")
    public String consoleAppResourcePermission(HttpServletResponse response, ModelMap map, @RequestParam String id, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam(required = false) Boolean upload) throws IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        map.addAttribute("upload", upload);

        AppResource appResource = appResourceDao.loadById(id, appDef);
        
        if (appResource == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }
        
        map.addAttribute("appResource", appResource);
        map.addAttribute("properties", PropertyUtil.propertiesJsonLoadProcessing(appResource.getPermissionProperties()));
        
        return "console/apps/appResourcePermission";
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/resource/permission/submit", method = RequestMethod.POST)
    public String consoleAppResourcePermissionSubmit(HttpServletResponse response, ModelMap map, @RequestParam String id, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam(required = false) String permissionProperties) throws IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        
        AppResource appResource = appResourceDao.loadById(id, appDef);
        
        if (appResource == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }
        
        map.addAttribute("appResource", appResource);
        appResource.setPermissionProperties(PropertyUtil.propertiesJsonStoreProcessing(appResource.getPermissionProperties(), permissionProperties));
        Map<String, Object> value = PropertyUtil.getPropertiesValueFromJson(appResource.getPermissionProperties());
        if (value.containsKey("permission") && value.get("permission") instanceof Map && ((Map) value.get("permission")).containsKey("className")) {
            Map permission = (Map) value.get("permission");
            appResource.setPermissionClass(permission.get("className").toString());
        }
        
        appResourceDao.update(appResource);
        
        String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
        String url = contextPath + "/web/console/app/" + appDef.getId() + "/" + appDef.getVersion() + "/resources";
        map.addAttribute("url", url);
        return "console/apps/dialogClose";
    }

    @RequestMapping("/json/console/app/(*:appId)/(~:version)/resource/list")
    public void consoleAppResourceListJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "filter", required = false) String filterString, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        Collection<AppResource> resources = null;
        Long count = null;

        if (appDef != null) {
            resources = appResourceDao.getResources(filterString, appDef, sort, desc, start, rows);
            count = appResourceDao.getResourcesCount(filterString, appDef);
        }

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        if (resources != null && resources.size() > 0) {
            for (AppResource r : resources) {
                Map data = new HashMap();
                data.put("id", r.getId());
                data.put("filesize", r.getFilesizeString());
                data.put("permissionClass", r.getPermissionClass());
                Plugin p = pluginManager.getPlugin(r.getPermissionClass());
                data.put("permissionClassLabel", (p != null)?p.getI18nLabel():"");
                data.put("permissionProperties", r.getPermissionProperties());
                String imageUrl = getResourceUrl(appDef, r);
                data.put("image", imageUrl);

                jsonObject.append("data", data);
            }
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    public String getResourceUrl(AppDefinition appDef, AppResource appResource) {
        HttpServletRequest request = WorkflowUtil.getHttpServletRequest();
        String appPath = "/" + appDef.getAppId() + "/" + appDef.getVersion();
        String resourceUrl = request.getContextPath() + "/web/app" + appPath + "/resources/" + appResource.getId();

        String extension = "";
        if (resourceUrl != null && resourceUrl.contains(".")) {
            extension = resourceUrl.substring(resourceUrl.lastIndexOf(".") + 1);
        }

        List<String> imageExtensions = Arrays.asList("jpg", "jpeg", "png", "gif", "bmp", "webp");

        if (imageExtensions.contains(extension.toLowerCase())) {
            return resourceUrl;
        } else {
            return appResource.getId();
        }
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/resource/delete", method = RequestMethod.POST)
    public String consoleAppResourceDelete(@RequestParam(value = "ids") String ids, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            appResourceDao.delete(id, appDef);
        }
        return "console/apps/dialogClose";
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/pluginDefault/create")
    public String consoleAppPluginDefaultCreate(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        map.addAttribute("pluginType", getPluginTypeForDefaultProperty());

        return "console/apps/pluginDefaultCreate";
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/pluginDefault/config")
    public String consoleAppPluginDefaultConfig(ModelMap map, HttpServletRequest request, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam("id") String id, @RequestParam(required = false) String action) throws UnsupportedEncodingException, IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        Plugin plugin = pluginManager.getPlugin(id);

        PluginDefaultProperties pluginDefaultProperties = pluginDefaultPropertiesDao.loadById(id, appDef);
        
        if (pluginDefaultProperties != null && pluginDefaultProperties.getPluginProperties() != null && pluginDefaultProperties.getPluginProperties().trim().length() > 0) {
            String propertiseValue = PropertyUtil.parsePluginProperties(pluginDefaultProperties.getPluginProperties()).toString();
            map.addAttribute("properties", PropertyUtil.propertiesJsonLoadProcessing(propertiseValue));
        }

        if (plugin instanceof PropertyEditable) {
            PropertyEditable pe = (PropertyEditable) plugin;
            map.addAttribute("propertyEditable", pe);
            map.addAttribute("propertiesDefinition", PropertyUtil.injectHelpLink(plugin.getHelpLink(), pe.getPropertyOptions()));
        } else {
            map.addAttribute("propertiesDefinition", PropertyUtil.getConvertedPropertyOptions(plugin));
        }

        String url = request.getContextPath() + "/web/console/app/" + appDef.getId() + "/" + appDef.getVersion() + "/pluginDefault/submit/";
        if (pluginDefaultProperties == null) {
            url += "create";
        } else {
            url += "edit";
        }
        url += "?param_id=" + ClassUtils.getUserClass(plugin).getName();

        map.addAttribute("appDef", appDef);
        map.addAttribute("plugin", plugin);
        map.addAttribute("skipValidation", false);
        map.addAttribute("actionUrl", url);

        return "console/plugin/pluginConfig";
    }

    @RequestMapping(value = "/console/app/(*:param_appId)/(~:param_version)/pluginDefault/submit/(*:param_action)", method = RequestMethod.POST)
    public String consoleAppPluginDefaultSubmit(ModelMap map, HttpServletResponse response, HttpServletRequest request, @RequestParam("param_action") String action, @RequestParam("param_appId") String appId, @RequestParam(value = "param_version", required = false) String version, @RequestParam("param_id") String id, @RequestParam(required = false) String pluginProperties) throws IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);

        PluginDefaultProperties pluginDefaultProperties = null;

        if ("create".equals(action)) {
            pluginDefaultProperties = new PluginDefaultProperties();
            pluginDefaultProperties.setAppDefinition(appDef);
            pluginDefaultProperties.setId(id);
        } else {
            pluginDefaultProperties = pluginDefaultPropertiesDao.loadById(id, appDef);
        }
        
        if (pluginDefaultProperties == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }

        try {
            Plugin plugin = (Plugin) pluginManager.getPlugin(id);
            pluginDefaultProperties.setPluginName(plugin.getName());
            pluginDefaultProperties.setPluginDescription(plugin.getDescription());
        } catch (Exception e) {
        }

        if (pluginProperties == null) {
            //request params
            Map<String, String> propertyMap = new HashMap();
            Enumeration<String> e = request.getParameterNames();
            while (e.hasMoreElements()) {
                String paramName = e.nextElement();

                if (!paramName.startsWith("param_")) {
                    String[] paramValue = (String[]) request.getParameterValues(paramName);
                    propertyMap.put(paramName, CsvUtil.getDeliminatedString(paramValue));
                }
            }

            // form csv properties
            StringWriter sw = new StringWriter();
            try {
                CSVWriter writer = new CSVWriter(sw);
                Iterator it = propertyMap.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, String> pairs = (Map.Entry) it.next();
                    writer.writeNext(new String[]{pairs.getKey(), pairs.getValue()});
                }
                writer.close();
            } catch (Exception ex) {
                LogUtil.error(getClass().getName(), ex, "");
            }
            String pluginProps = sw.toString();
            pluginDefaultProperties.setPluginProperties(pluginProps);
        } else {
            pluginDefaultProperties.setPluginProperties(PropertyUtil.propertiesJsonStoreProcessing(pluginDefaultProperties.getPluginProperties(), pluginProperties));
        }

        if ("create".equals(action)) {
            pluginDefaultPropertiesDao.add(pluginDefaultProperties);
        } else {
            pluginDefaultPropertiesDao.update(pluginDefaultProperties);
        }
        String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
        String url = contextPath + "/web/console/app/" + appDef.getId() + "/" + appDef.getVersion() + "/properties";
        map.addAttribute("url", url);
        return "console/apps/dialogClose";
    }

    @RequestMapping("/json/console/app/(*:appId)/(~:version)/pluginDefault/list")
    public void consolePluginDefaultListJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "filter", required = false) String filterString, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        Collection<PluginDefaultProperties> pluginDefaultPropertiesList = null;
        Long count = null;

        if (appDef != null) {
            pluginDefaultPropertiesList = pluginDefaultPropertiesDao.getPluginDefaultPropertiesList(filterString, appDef, sort, desc, start, rows);
            count = pluginDefaultPropertiesDao.getPluginDefaultPropertiesListCount(filterString, appDef);
        }

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        if (pluginDefaultPropertiesList != null && pluginDefaultPropertiesList.size() > 0) {
            for (PluginDefaultProperties pluginDefaultProperties : pluginDefaultPropertiesList) {
                Map data = new HashMap();
                data.put("id", pluginDefaultProperties.getId());
                Plugin p = pluginManager.getPlugin(pluginDefaultProperties.getId());
                if (p != null) {
                    data.put("pluginName", p.getI18nLabel());
                    data.put("pluginDescription", p.getI18nDescription());
                    jsonObject.append("data", data);
                } else {
                    count--;
                }
            }
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/pluginDefault/delete", method = RequestMethod.POST)
    public String consoleAppPluginDefaultDelete(@RequestParam(value = "ids") String ids, @RequestParam String appId, @RequestParam(required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        pluginDefaultPropertiesDao.delete(ids.split(","), appDef);
        return "console/apps/dialogClose";
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/forms") 
    public String consoleFormList(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        String result = checkVersionExist(map, appId, version);
        if (result != null) {
            return result;
        }
        
        if (version != null && !version.isEmpty()) {
            version = "/" + version;
        }
        return "redirect:/web/console/app/"+appId+version+"/builders";
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/builders")
    public String consoleBuilderList(ModelMap map, @RequestParam String appId, @RequestParam(required = false) String version) {
        String result = checkVersionExist(map, appId, version);       
        String baseDir = AppDevUtil.getAppDevBaseDirectory();       
        if (result != null) {
            Collection<AppDefinition> appDefList = appDefinitionDao.findVersions(appId, null, null, null, null);
            TreeMap<Long, AppDefinition> appDefMap = new TreeMap<>();
            if (!appDefList.isEmpty()) {
                for (AppDefinition appDef: appDefList) {
                    appDefMap.put(appDef.getVersion(), appDef);
                }            
            
                if (!AppDevUtil.isGitDisabled()) {
                // get app versions from Git
                    try {                                              
                        AppDefinition appDef = appDefList.iterator().next();
                        Properties prop = AppDevUtil.getAppDevProperties(appDef);
                        String gitUri = prop.getProperty(PROPERTY_GIT_URI);
                        String gitUsername = prop.getProperty(PROPERTY_GIT_USERNAME);
                        String gitPassword = prop.getProperty(PROPERTY_GIT_PASSWORD);

                        if (gitUri != null && gitUsername != null && gitPassword != null) {
                            String gitBranch = getGitBranchName(appDef);
                            String projectDirName = getAppGitDirectory(appDef);
                            File projectDir = AppDevUtil.dirSetup(baseDir, projectDirName);
                            try (Git localGit = AppDevUtil.gitInit(projectDir)) {
                                AppDevUtil.gitAddRemote(localGit, gitUri);
                                AppDevUtil.gitPull(projectDir, localGit, gitBranch, gitUri, gitUsername, gitPassword, MergeStrategy.RECURSIVE, appDef);
                            }
                            List<String> branches = AppDevUtil.getAppGitBranches(appDef);
                            for (String branch : branches) {
                                int versionIndex = branch.lastIndexOf("_");
                                String newVersion = (versionIndex != -1) ? branch.substring(versionIndex + 1) : null;
                                if (newVersion != null && !appDefMap.containsKey(Long.valueOf(newVersion)) && newVersion.equals(version)) {
                                    AppDefinition newAppDef = appService.createNewAppDefinitionVersion(appId, appDefinitionDao.getLatestVersion(appId));
                                }
                            }
                        }
                    } catch(Exception e) {
                        LogUtil.error(getClass().getName(), e, e.getMessage());
                    }
                }
            } else {
                return result;
            }        
        }

        AppDefinition appDef = appDefinitionDao.loadAndRefreshVersion(appId, AppUtil.convertVersionToLong(version));
        if (appDef == null) {
            return result;
        }
        checkAppPublishedVersion(appDef);
        map.addAttribute("appId", appDef.getId());
        map.addAttribute("appVersion", appDef.getVersion());
        map.addAttribute("appDefinition", appDef);
        map.addAttribute("isAppCreator", WorkflowUtil.isCurrentUserInRole(WorkflowUserManager.ROLE_APP_CREATOR) && WorkflowUtil.getCurrentUsername().equals(appDef.getCreatedBy()));

        Properties props = AppDevUtil.getAppDevProperties(appDef);
        String properties = "{}";
        try {
            JSONObject jsonObject = new JSONObject();
            jsonObject.put("id", appDef.getAppId());
            jsonObject.put("name", appDef.getName());
            jsonObject.put(WorkflowUserManager.ROLE_ADMIN, props.getProperty(WorkflowUserManager.ROLE_ADMIN));
            jsonObject.put(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP, props.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP));
            jsonObject.put("orgId", props.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_ORG));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_URI, props.getProperty(AppDevUtil.PROPERTY_GIT_URI));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_USERNAME, props.getProperty(AppDevUtil.PROPERTY_GIT_USERNAME));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_PASSWORD, AppDevUtil.protectGitPassword(props.getProperty(AppDevUtil.PROPERTY_GIT_PASSWORD)));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_CONFIG_EXCLUDE_COMMIT, props.getProperty(AppDevUtil.PROPERTY_GIT_CONFIG_EXCLUDE_COMMIT));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_CONFIG_PULL, props.getProperty(AppDevUtil.PROPERTY_GIT_CONFIG_PULL));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_CONFIG_AUTO_SYNC, props.getProperty(AppDevUtil.PROPERTY_GIT_CONFIG_AUTO_SYNC));
            jsonObject.put(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, props.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "true"));
            jsonObject.put(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, props.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, "true"));
            jsonObject.put(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS, props.getProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS, "true"));
            properties = jsonObject.toString(4);
        } catch (Exception e) {
            LogUtil.error(ConsoleWebController.class.getName(), e, "");
        }
        map.addAttribute("allowAppCreatorManageExportPermissions", "true".equals(props.getProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS, "true")));
        map.addAttribute("properties", PropertyUtil.propertiesJsonLoadProcessing(properties));
        
        ConsoleWebPlugin consoleWebPlugin = (ConsoleWebPlugin)pluginManager.getPlugin(ConsoleWebPlugin.class.getName());

        // get app info
        String appInfo = consoleWebPlugin.getAppInfo(appId, version);
        map.addAttribute("appInfo", appInfo);

        String systemTheme = setupManager.getSettingValue("systemTheme");
        map.addAttribute("systemTheme", systemTheme);
        return "console/apps/builders";
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/builders/missingPlugins")
    public void consoleBuilderMissingPlugins(Writer writer, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        JSONObject jsonObject = new JSONObject();
        if (appDef != null) {
            List<String> missingPlugins = AppUtil.findMissingPlugins(appDef);
            jsonObject.accumulate("result", missingPlugins);
            jsonObject.accumulate("error", ResourceBundleUtil.getMessage("dependency.tree.warning.MissingPlugin"));
        } else {
            jsonObject.accumulate("error", "App not found!");
        }
        
        AppUtil.writeJson(writer, jsonObject, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/builders/missingAndupdateAvailablePlugins")
    public void consoleBuilderMissingAndupdateAvailablePlugins(Writer writer, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        JSONObject jsonObject = new JSONObject();
        if (appDef != null) {
            jsonObject.put("missing", AppUtil.findMissingPlugins(appDef));

            JSONObject updatePlugins = MarketplaceUtil.getInstalledBundledList(appDef, null, null, true, null, null, null, null);
            if (updatePlugins != null && updatePlugins.has("data")) {
                JSONArray pluginList = updatePlugins.getJSONArray("data");
                JSONArray updateList = new JSONArray();
                for (int i =0; i< pluginList.length(); i++) {
                    JSONObject p = pluginList.getJSONObject(i);
                    updateList.put("<a class=\"marketplace-plugin\" data-id=\""+StringUtil.escapeString(p.getString("id"), StringUtil.TYPE_HTML)
                                    +"\" href=\""+StringUtil.escapeString(p.getString("url"), StringUtil.TYPE_HTML)
                                    +"\" target=\"_blank\">"+StringUtil.escapeString(p.getString("label"), StringUtil.TYPE_HTML)
                                    +" (" + StringUtil.escapeString(p.getString("version"), StringUtil.TYPE_HTML)
                                    + " >> " + StringUtil.escapeString(p.getString("latestVersion"), StringUtil.TYPE_HTML)
                                    + ")"
                                    +"</a>");
                }
                jsonObject.put("update", updateList);
            }

            jsonObject.put("error", ResourceBundleUtil.getMessage("dependency.tree.warning.MissingPlugin"));
        } else {
            jsonObject.put("error", "App not found!");
        }

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    @RequestMapping("/json/console/app/(*:appId)/(~:version)/builders/pluginStatus")
    public void consoleBuilderPluginStatus(Writer writer, @RequestParam String appId, @RequestParam(required = false) String version) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        JSONObject jsonObject = new JSONObject();
        if (appDef != null) {
            List<String> missingClasses = AppUtil.findMissingPluginClasses(appDef);
            Map<String, Set<String>> usages = AppUtil.findPluginUsages(appDef, missingClasses);
            jsonObject.put("missing", MarketplaceUtil.getMissingPluginDetails(missingClasses, usages));
            jsonObject.put("updates", MarketplaceUtil.getPluginUpdateDetails(appDef));
            jsonObject.put("marketplaceAvailable", MarketplaceUtil.isMarketplaceDataAvailable());

            String marketPlaceUrl = ResourceBundleUtil.getMessage("appCenter.link.marketplace.url");
            jsonObject.put("canInstall", marketPlaceUrl != null && !marketPlaceUrl.isEmpty());
        } else {
            jsonObject.put("error", "App not found!");
        }

        AppUtil.writeJson(writer, jsonObject, null);
    }

    //Add a method to check for generated environment variables
    private List<String> findGeneratedEnvVars(AppDefinition appDef) {
        List<String> generatedIds = new ArrayList<>();
        if (appDef != null && appDef.getEnvironmentVariableList() != null) {
            for (EnvironmentVariable envVar : appDef.getEnvironmentVariableList()) {
                if (envVar.getId() != null && envVar.getId().startsWith("__gen_missing_id_")) {
                    generatedIds.add(envVar.getId());
                }
            }
        }
        return generatedIds;
    }

    //Add a new REST endpoint for checking generated environment variables
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/builders/missingEnvVars")
    public void consoleBuilderMissingEnvVars(Writer writer, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        JSONObject jsonObject = new JSONObject();
        if (appDef != null) {
            List<String> generatedEnvVars = findGeneratedEnvVars(appDef);
            jsonObject.accumulate("result", generatedEnvVars);
            if (!generatedEnvVars.isEmpty()) {
                jsonObject.accumulate("error",  ResourceBundleUtil.getMessage("dependency.tree.warning.MissingAppVariable"));
            }
        } else {
            jsonObject.accumulate("error", "App not found!");
        }

        AppUtil.writeJson(writer, jsonObject, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/builders/overview")
    public void consoleBuilderOverview(Writer writer, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        if (appDef != null) {
            writer.write(AppOverviewUtil.getOverview(appDef));
        }
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/builders/overviewTools")
    public void consoleBuilderOverviewTools(Writer writer, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        Map<String, AppOverviewTool> tools = AppOverviewUtil.getTools();
        
        JSONArray jsonArr = new JSONArray();
        for (AppOverviewTool tool : tools.values()) {
            JSONObject obj = new JSONObject();
            obj.put("icon", tool.getIcon());
            obj.put("label", tool.getI18nLabel());
            obj.put("className", tool.getClassName());
            
            jsonArr.put(obj);
        }
        
        AppUtil.writeJson(writer, jsonArr, callback);
    }

    protected void checkAppPublishedVersion(AppDefinition appDef) {
        String appId = appDef.getId();
        Long publishedVersion = appService.getPublishedVersion(appId);
        if (publishedVersion == null || publishedVersion <= 0) {
            appDef.setPublished(Boolean.FALSE);
        }
    }

    @RequestMapping("/json/console/app/(*:appId)/(~:version)/forms")
    public void consoleFormListJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "name", required = false) String name, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {

        Collection<FormDefinition> formDefinitionList = null;
        Long count = null;

        AppDefinition appDef = appService.getAppDefinition(appId, version);
        formDefinitionList = formDefinitionDao.getFormDefinitionList(name, appDef, sort, desc, start, rows);
        count = formDefinitionDao.getFormDefinitionListCount(null, appDef);

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        for (FormDefinition formDef : formDefinitionList) {
            Map data = new HashMap();
            data.put("id", formDef.getId());
            data.put("name", formDef.getName());
            data.put("tableName", formDef.getTableName());
            data.put("dateCreated", TimeZoneUtil.convertToTimeZone(formDef.getDateCreated(), null, AppUtil.getAppDateFormat()));
            data.put("dateModified", TimeZoneUtil.convertToTimeZone(formDef.getDateModified(), null, AppUtil.getAppDateFormat()));
            jsonObject.append("data", data);
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    @RequestMapping("/json/console/app/(*:appId)/(~:version)/forms/options")
    public void consoleFormOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "name", required = false) String name, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows, @RequestParam(value = "customAppId", required = false) String customAppId) throws IOException, JSONException {

        Collection<FormDefinition> formDefinitionList = null;

        if (sort == null) {
            sort = "name";
            desc = false;
        }
        
        AppDefinition appDef = null;
        if (customAppId != null && !customAppId.isEmpty()) {
            appDef = appService.getPublishedAppDefinition(customAppId);
        } else {
            if (version == null || version.isEmpty()) {
                Long appVersion = appService.getPublishedVersion(appId);
                if (appVersion != null) {
                    version = appVersion.toString();
                }
            }
            appDef = appService.getAppDefinition(appId, version);
        }
        
        if (appDef != null) {
            formDefinitionList = formDefinitionDao.getFormDefinitionList(null, appDef, sort, desc, start, rows);
        } else {
            formDefinitionList = new ArrayList<FormDefinition>();
        }

        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        for (FormDefinition formDef : formDefinitionList) {
            Map data = new HashMap();
            data.put("value", formDef.getId());
            data.put("label", formDef.getName());
            jsonArray.put(data);
        }
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/formsWithCustomTable/options")
    public void consoleFormWithCustomTableOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "name", required = false) String name, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {

        Collection<FormDefinition> formDefinitionList = null;

        if (sort == null) {
            sort = "name";
            desc = false;
        }

        AppDefinition appDef = appService.getAppDefinition(appId, version);
        formDefinitionList = formDefinitionDao.getFormDefinitionList(null, appDef, sort, desc, start, rows);

        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        for (FormDefinition formDef : formDefinitionList) {
            Map data = new HashMap();
            data.put("value", formDef.getId());
            data.put("label", formDef.getName());
            jsonArray.put(data);
        }
        
        Collection<String> customTables = CustomFormDataTableUtil.getTables(appDef);
        for (String table : customTables) {
            Map data = new HashMap();
            data.put("value", table);
            data.put("label", table);
            jsonArray.put(data);
        }
        
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/form/tableName/options")
    public void consoleFormTableNameOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        Collection<String> tableNameList = null;
        if (appDef != null) {
            tableNameList = formDefinitionDao.getTableNameList(appDef);
        } else {
            tableNameList = new ArrayList<String>();
        }
        Set<String> existingTables = new HashSet<String>();
        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        for (String name : tableNameList) {
            existingTables.add(name);
            Map data = new HashMap();
            data.put("value", name);
            data.put("label", name);
            jsonArray.put(data);
        }
        
        Collection<String> customTables = CustomFormDataTableUtil.getTables(appDef);
        for (String table : customTables) {
            if (!existingTables.contains(table)) {
                Map data = new HashMap();
                data.put("value", table);
                data.put("label", table);
                jsonArray.put(data);
            }
        }
        
        jsonArray = sortJSONArray(jsonArray, "label", false);
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/form/columns/options")
    public void consoleFormColumnsOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "formDefId", required = false) String formDefId, @RequestParam(value = "tableName", required = false) String formTable, @RequestParam(value = "tables", required = false) String tables, @RequestParam(value = "fields", required = false) String fields, @RequestParam(value = "customAppId", required = false) String customAppId) throws IOException, JSONException {
        AppDefinition appDef = null;
        if (customAppId != null && !customAppId.isEmpty()) {
            appDef = appService.getPublishedAppDefinition(customAppId);
        } else {
            appDef = appService.getAppDefinition(appId, version);
        }
        
        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        
        try {
            if (formDefId != null) {
                String tableName = appService.getFormTableName(appDef, formDefId);
                if (tableName != null) {
                    populateColumns(jsonArray, tableName, false);
                } else {
                    populateColumns(jsonArray, formDefId, false);
                }
            }
            if (formTable != null) {
                populateColumns(jsonArray, formTable, false);
            }
            
            if (tables != null && !tables.isEmpty()) {
                for (String t : tables.split(";")) {
                    populateColumns(jsonArray, t, true);
                }
            }
            
            if (fields != null && !fields.isEmpty()) {
                for (String t : fields.split(";")) {
                    Map m = new HashMap();
                    m.put("value", t);
                    m.put("label", t);
                    jsonArray.put(m);
                }
            }
        } catch (Exception e) {
            //ignore
        }
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/form/binder/columns/options")
    public void consoleFormBinderColumnsOptionsJson(Writer writer, HttpServletRequest request, HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam String binderJson) throws IOException, JSONException {
        // Instantiates the binder from request JSON and calls getEntity(), which for the database
        // wizard binders opens a JDBC connection from the request's driver/url/credentials. Served
        // from "/web/json/*", which CSRFGuard excludes, so require the CSRF token (the property
        // editor sends it on every XHR).
        if (!SecurityUtil.validateCsrfToken(request)) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        
        try {
            if (binderJson != null && !binderJson.isEmpty()) {
                JSONObject binderObj = new JSONObject(binderJson);
                if (!binderObj.isNull(FormUtil.PROPERTY_CLASS_NAME)) {
                    String className = binderObj.getString(FormUtil.PROPERTY_CLASS_NAME);
                    if (className != null && className.trim().length() > 0) {
                        FormBinder  binder = (FormBinder) pluginManager.getPlugin(className);
                        if (binder != null && binder instanceof FormERDEntityRetriever) {
                            // set child properties
                            Map<String, Object> properties = FormUtil.parsePropertyFromJsonObject(binderObj);
                            binder.setProperties(properties);
                            
                            for (String id : ((FormERDEntityRetriever) binder).getEntity().getFields().keySet()) {
                                Map m = new HashMap();
                                m.put("value", id);
                                m.put("label", id);
                                jsonArray.put(m);
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            //ignore
        }
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/datalist/columns/options")
    public void consoleDatalistColumnsOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "listId", required = false) String datalistId) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        
        try {
            DatalistDefinition datalistDefinition = datalistDefinitionDao.loadById(datalistId, appDef);
        
            if (datalistDefinition != null) {
                String json = datalistDefinition.getJson();
                if (json != null) {
                    // strip enclosing brackets
                    json = json.trim();
                    if (json.startsWith("(")) {
                        json = json.substring(1);
                    }
                    if (json.endsWith(")")) {
                        json = json.substring(0, json.length() - 1);
                    }
                    JSONObject obj = new JSONObject(json);
                    JSONArray columns = obj.getJSONArray(JsonUtil.PROPERTY_COLUMNS);
                    
                    for (int i = 0; i < columns.length(); i++) {
                        JSONObject column = columns.getJSONObject(i);
                        String name = column.get(JsonUtil.PROPERTY_NAME).toString();
                        
                        Map op = new HashMap();
                        op.put("value", name);
                        op.put("label", name);
                        jsonArray.put(op);
                    }
                }
            }
        } catch (Exception e) {
            //ignore
        }
        jsonArray = sortJSONArray(jsonArray, "label", false);
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/userview/menu/options")
    public void consoleUserviewMenuOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "userviewId", required = false) String userviewId) throws IOException, JSONException {
        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        
        try {
            for (Iterator<String> i = userviewService.getAllMenuIds(appId, version, userviewId).iterator(); i.hasNext();) {
                String id = i.next();
                blank = new HashMap();
                blank.put("value", id);
                blank.put("label", id);
                jsonArray.put(blank);
            }
        } catch (Exception e) {
            //ignore
        }
        jsonArray = sortJSONArray(jsonArray, "label", false);
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/userview/menu/tree/options")
    public void consoleUserviewMenuTreeOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "userviewId", required = false) String userviewId, @RequestParam(value = "customAppId", required = false) String customAppId) throws IOException, JSONException {
        AppDefinition appDef = null;
        if (customAppId != null && !customAppId.isEmpty()) {
            appDef = appService.getPublishedAppDefinition(customAppId);
        } else {
            if (version == null || version.isEmpty()) {
                Long appVersion = appService.getPublishedVersion(appId);
                if (appVersion != null) {
                    version = appVersion.toString();
                }
            }
            appDef = appService.getAppDefinition(appId, version);
        }
        JSONObject obj = userviewService.getMenuTree(appDef, userviewId);
        
        AppUtil.writeJson(writer, obj, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/workflowVariable/options")
    public void consoleWorkflowVariableOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        
        try {
            Map<String, String> options = new HashMap<String, String>();
            Collection<WorkflowProcess> processList = null;
            if (appDef != null) {
                PackageDefinition packageDefinition = appDef.getPackageDefinition();
                if (packageDefinition != null) {
                    Long packageVersion = packageDefinition.getVersion();
                    processList = workflowManager.getProcessList(appId, packageVersion.toString());
                    for (WorkflowProcess wp : processList) {
                        String processDefId = wp.getId();
                        Collection<WorkflowVariable> variableList = workflowManager.getProcessVariableDefinitionList(processDefId);

                        for (WorkflowVariable v : variableList) {
                            String processname = options.get(v.getId());
                            if (processname != null) {
                                processname += ", " + wp.getName();
                            } else {
                                processname = wp.getName();
                            }
                            options.put(v.getId(), processname);
                        }
                    }
                }
            }
            
            if (!options.isEmpty()) {
                for (String key : options.keySet()) {
                    Map<String, String> op = new HashMap<String, String>();
                    op.put("value", key);
                    op.put("label", key + " (" + options.get(key) + ")");
                    jsonArray.put(op);
                }
            }
        } catch (Exception e) {
            //ignore
        }
        jsonArray = sortJSONArray(jsonArray, "label", false);
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/envVariable/options")
    public void consoleEnvVariableOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        
        try {
            if (appDef != null) {
                Collection<EnvironmentVariable> envList = appDef.getEnvironmentVariableList();
                if (envList != null) {
                    for (EnvironmentVariable e : envList) {
                        Map op = new HashMap();
                        op.put("value", e.getId());
                        op.put("label", e.getId());
                        jsonArray.put(op);
                    }
                }
            }
        } catch (Exception e) {
            //ignore
        }
        jsonArray = sortJSONArray(jsonArray, "label", false);
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/appResource/options")
    public void consoleAppResourceOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        
        try {
            if (appDef != null) {
                Collection<AppResource> list = appDef.getResourceList();
                if (list != null) {
                    for (AppResource r : list) {
                        Map op = new HashMap();
                        op.put("value", r.getId());
                        op.put("label", r.getId());
                        jsonArray.put(op);
                    }
                }
            }
        } catch (Exception e) {
            //ignore
        }
        jsonArray = sortJSONArray(jsonArray, "label", false);
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/processActivity/options")
    public void consoleProcessActivityOptionsJson(Writer writer, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        JSONObject jsonObject = new JSONObject();
        
        try {
            if (appDef != null) {
                PackageDefinition packageDefinition = appDef.getPackageDefinition();
                if (packageDefinition != null) {
                    Long packageVersion = packageDefinition.getVersion();
                    Collection<WorkflowProcess> processList = workflowManager.getProcessList(appId, packageVersion.toString());
                    for (WorkflowProcess wp : processList) {
                        JSONArray arr = new JSONArray();
                        
                        JSONObject runprocess = new JSONObject();
                        runprocess.put("value", WorkflowUtil.ACTIVITY_DEF_ID_RUN_PROCESS);
                        runprocess.put("label", ResourceBundleUtil.getMessage("console.process.config.label.startProcess"));
                        arr.put(runprocess);
                        
                        //get activity list
                        Collection<WorkflowActivity> activityList = workflowManager.getProcessActivityDefinitionList(wp.getId());
                        if (activityList != null) {
                            for (WorkflowActivity act : activityList) {
                                if (act.getType().equals(WorkflowActivity.TYPE_NORMAL)) {
                                    JSONObject temp = new JSONObject();
                                    temp.put("value", act.getId());
                                    temp.put("label", act.getName());
                                    arr.put(temp);
                                }
                            }
                        } 
        
                        jsonObject.put(wp.getName(), arr);
                    }
                }
            }
        } catch (Exception e) {
            //ignore
        }
        AppUtil.writeJson(writer, jsonObject, callback);
    }
    
    @RequestMapping("/json/console/app/options")
    public void consoleAppOptionsJson(Writer writer, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        
        try {
            Collection<AppDefinition> appDefinitionList = appService.getUnprotectedAppList();
            if (appDefinitionList != null) {
                for (AppDefinition a : appDefinitionList) {
                    Map op = new HashMap();
                    op.put("value", a.getAppId());
                    op.put("label", a.getName());
                    jsonArray.put(op);
                }
            }
        } catch (Exception e) {
            //ignore
        }
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    @RequestMapping("/json/console/timezone/options")
    public void consoleTimezoneOptionsJson(Writer writer, @RequestParam(value = "callback", required = false) String callback) throws IOException, JSONException {
        JSONArray jsonArray = new JSONArray();
        Map blank = new HashMap();
        blank.put("value", "");
        blank.put("label", "");
        jsonArray.put(blank);
        
        try {
            Map<String, String> list = TimeZoneUtil.getList();
            if (list != null) {
                for (Map.Entry e : list.entrySet()) {
                    Map op = new HashMap();
                    op.put("value", e.getKey());
                    op.put("label", e.getValue());
                    jsonArray.put(op);
                }
            }
        } catch (Exception e) {
            //ignore
        }
        AppUtil.writeJson(writer, jsonArray, callback);
    }
    
    protected void populateColumns(JSONArray jsonArray, String tableName, boolean prefix) {
        JSONArray cjsonArray = new JSONArray();
        String prefixString = "";
        if (prefix) {
            prefixString = tableName;
            if (prefixString.startsWith("app_fd_")) {
                prefixString = prefixString.substring("app_fd_".length());
            }
            prefixString += ".";
        }
        Collection<String> columnNames = formDataDao.getFormDefinitionColumnNames(tableName);
        Map id = new HashMap();
        id.put("value", prefixString + FormUtil.PROPERTY_ID);
        id.put("label", prefixString + FormUtil.PROPERTY_ID);
        cjsonArray.put(id);
        for (String columnName : columnNames) {
            Map data = new HashMap();
            data.put("value", prefixString + columnName);
            data.put("label", prefixString + columnName);
            cjsonArray.put(data);
        }
        Map cd = new HashMap();
        cd.put("value", prefixString + FormUtil.PROPERTY_DATE_CREATED);
        cd.put("label", prefixString + FormUtil.PROPERTY_DATE_CREATED);
        cjsonArray.put(cd);
        Map md = new HashMap();
        md.put("value", prefixString + FormUtil.PROPERTY_DATE_MODIFIED);
        md.put("label", prefixString + FormUtil.PROPERTY_DATE_MODIFIED);
        cjsonArray.put(md);
        Map mdb = new HashMap();
        mdb.put("value", prefixString + FormUtil.PROPERTY_MODIFIED_BY);
        mdb.put("label", prefixString + FormUtil.PROPERTY_MODIFIED_BY);
        cjsonArray.put(mdb);
        Map cdb = new HashMap();
        cdb.put("value", prefixString + FormUtil.PROPERTY_CREATED_BY);
        cdb.put("label", prefixString + FormUtil.PROPERTY_CREATED_BY);
        cjsonArray.put(cdb);
        Map mdbn = new HashMap();
        mdbn.put("value", prefixString + FormUtil.PROPERTY_MODIFIED_BY_NAME);
        mdbn.put("label", prefixString + FormUtil.PROPERTY_MODIFIED_BY_NAME);
        cjsonArray.put(mdbn);
        Map cdbn = new HashMap();
        cdbn.put("value", prefixString + FormUtil.PROPERTY_CREATED_BY_NAME);
        cdbn.put("label", prefixString + FormUtil.PROPERTY_CREATED_BY_NAME);
        cjsonArray.put(cdbn);
        cjsonArray = sortJSONArray(cjsonArray, "label", false);
        try {
            for (int i = 0; i < cjsonArray.length(); i++) {
                jsonArray.put(cjsonArray.get(i));
            }
        } catch (Exception e){}
    } 

    @RequestMapping("/console/app/(*:appId)/(~:version)/form/create")
    public String consoleFormCreate(ModelMap model, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "activityDefId", required = false) String activityDefId, @RequestParam(value = "processDefId", required = false) String processDefId) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        model.addAttribute("appId", appDef.getId());
        model.addAttribute("appVersion", appDef.getVersion());
        model.addAttribute("appDefinition", appDef);
        model.addAttribute("formDefinition", new FormDefinition());
        model.addAttribute("activityDefId", activityDefId);
        model.addAttribute("processDefId", processDefId);
        
        Collection<AppDefinition> appDefinitionList = appService.getUnprotectedAppList();
        model.addAttribute("appList", appDefinitionList);
        
        return "console/apps/formCreate";
    }

    @RequestMapping("/json/console/app/(*:appId)/(~:version)/form/tableNameList")
    public void consoleFormTableNameList(Writer writer, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version) throws IOException, JSONException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        Collection<String> tableNameList = formDefinitionDao.getTableNameList(appDef);

        JSONObject jsonObject = new JSONObject();
        jsonObject.accumulate("tableName", tableNameList);
        if (callback != null && callback.trim().length() != 0) {
            writer.write(HtmlUtils.htmlEscape(callback) + "(" + jsonObject + ");");
        } else {
            jsonObject.write(writer);
        }
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/form/submit", method = RequestMethod.POST)
    public String consoleFormSubmit(ModelMap model, @ModelAttribute("formDefinition") FormDefinition formDefinition, BindingResult result, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "activityDefId", required = false) String activityDefId, @RequestParam(value = "processDefId", required = false) String processDefId, @RequestParam(value = "copyAppId", required = false) String copyAppId, @RequestParam(value = "copyFormId", required = false) String copyFormId) throws UnsupportedEncodingException {
        FormDefinition copy = null;
        if (copyAppId != null && !copyAppId.isEmpty() && copyFormId != null && !copyFormId.isEmpty()) {
            Long copyVersion = appService.getPublishedVersion(copyAppId);
            AppDefinition copyAppDef = appService.getAppDefinition(copyAppId, (copyVersion != null)?copyVersion.toString():null);
            copy = formDefinitionDao.loadById(copyFormId, copyAppDef);
        }

        AppDefinition appDef = appService.getAppDefinition(appId, version);

        // validate ID
        validator.validate(formDefinition, result);
        boolean invalid = result.hasErrors();
        if (!invalid) {
            // create form
            String defaultJson = FormUtil.generateDefaultForm(formDefinition.getId(), formDefinition, copy);
            formDefinition.setJson(defaultJson);
            Collection<String> errors = appService.createFormDefinition(appDef, formDefinition);
            if (!errors.isEmpty()) {
                model.addAttribute("errors", errors);
                invalid = true;
            }
        }

        String formId = formDefinition.getId();
        model.addAttribute("appId", appDef.getId());
        model.addAttribute("appVersion", appDef.getVersion());
        model.addAttribute("appDefinition", appDef);
        model.addAttribute("formId", formId);
        model.addAttribute("formDefinition", formDefinition);
        model.addAttribute("activityDefId", activityDefId);
        model.addAttribute("processDefId", processDefId);

        if (invalid) {
            Collection<AppDefinition> appDefinitionList = appService.getUnprotectedAppList();
            model.addAttribute("appList", appDefinitionList);
        
            return "console/apps/formCreate";
        } else {
            if (activityDefId != null && activityDefId.trim().length() > 0 && processDefId != null && processDefId.trim().length() > 0) {
                PackageDefinition packageDef = appDef.getPackageDefinition();
                boolean autoContinue = false;
                if (packageDef != null) {
                    autoContinue = appService.isActivityAutoContinue(packageDef.getId(), packageDef.getVersion().toString(), processDefId, activityDefId);
                }
                processDefId = WorkflowUtil.getProcessDefIdWithoutVersion(processDefId);
                PackageActivityForm activityForm = new PackageActivityForm();
                activityForm.setProcessDefId(processDefId);
                activityForm.setActivityDefId(activityDefId);
                activityForm.setType(PackageActivityForm.ACTIVITY_FORM_TYPE_SINGLE);
                activityForm.setFormId(formId);
                activityForm.setAutoContinue(autoContinue);

                packageDefinitionDao.addAppActivityForm(appId, appDef.getVersion(), activityForm);
                model.addAttribute("processDefId", URLEncoder.encode(processDefId, "UTF-8"));
            }

            return "console/apps/formSaved";
        }
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/form/(*:formId)/update", method = RequestMethod.POST)
    public String consoleFormUpdate(ModelMap map, HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "formId") String formId, @RequestParam(value = "json") String json) throws IOException {
        String result = checkVersionExist(map, appId, version);
        if (result != null) {
            return result;
        }        
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        // load existing form definition and update fields
        FormDefinition formDef = formDefinitionDao.loadById(formId, appDef);
        
        if (formDef == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }
        
        Form form = (Form) formService.createElementFromJson(json);
        String tableName = form.getPropertyString("tableName");
        // reject a changed table name that is not letters, numbers and underscores (an existing
        // legacy value, or a missing one, is kept as is so the form can still be saved)
        String storedTableName = formDef.getTableName() != null ? formDef.getTableName() : "";
        if (!tableName.equals(storedTableName) && !FormUtil.isValidTableName(tableName)) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST, ResourceBundleUtil.getMessage("console.form.error.label.tableNameInvalid"));
            return null;
        }
        formDef.setName(form.getPropertyString("name"));
        formDef.setTableName(tableName);
        formDef.setJson(PropertyUtil.propertiesJsonStoreProcessing(formDef.getJson(), json));
        formDef.setDescription(form.getPropertyString("description"));

        // update
        formDefinitionDao.update(formDef);
        formDataDao.clearFormCache(form);
        return "console/apps/dialogClose";
    }

    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/form/delete", method = RequestMethod.POST)
    public String consoleFormDelete(ModelMap map, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "ids") String formId) {
        String result = checkVersionExist(map, appId, version);
        if (result != null) {
            return result;
        }
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        StringTokenizer strToken = new StringTokenizer(formId, ",");
        while (strToken.hasMoreTokens()) {
            String id = strToken.nextToken();
            formDefinitionDao.delete(id, appDef);
        }
        return "console/apps/dialogClose";
    }

    @RequestMapping("/console/run/apps")
    public String consoleRunApps(ModelMap model) {
        // get list of published apps.
        Collection<AppDefinition> resultAppDefinitionList = appService.getPublishedApps(null);
        model.addAttribute("appDefinitionList", resultAppDefinitionList);
        return "console/run/runApps";
    }

    @RequestMapping("/console/run/processes")
    public String consoleRunProcesses(ModelMap model) {
        // get list of published processes
        Map<AppDefinition, Collection<WorkflowProcess>> appProcessMap = appService.getPublishedProcesses(null);
        model.addAttribute("appDefinitionList", appProcessMap.keySet());
        model.addAttribute("appProcessMap", appProcessMap);
        return "console/run/runProcesses";
    }

    @RequestMapping("/console/run/inbox")
    public String consoleRunInbox(ModelMap model) {
        User user = directoryManager.getUserByUsername(WorkflowUtil.getCurrentUsername());
        if (user != null) {
            model.addAttribute("rssLink", "/web/rss/client/inbox?j_username=" + user.getUsername() + "&hash=" + user.getLoginHash());
        }
        // additional UserSecurity settings
        UserSecurity us = DirectoryUtil.getUserSecurity();
        model.addAttribute("userSecurity", us);
        return "console/run/inbox";
    }

    @RequestMapping("/console/setting/general")
    public String consoleSettingGeneral(ModelMap map) {
        Collection<Setting> settingList = setupManager.getSettingList("", null, null, null, null);

        Map<String, String> settingMap = new HashMap<String, String>();
        for (Setting setting : settingList) {
            if (SetupManager.MASTER_LOGIN_PASSWORD.equals(setting.getProperty()) || SetupManager.SMTP_PASSWORD.equals(setting.getProperty()) || "smtpStorepass".equals(setting.getProperty())) {
                settingMap.put(setting.getProperty(), SetupManager.SECURE_VALUE);
            } else {
                settingMap.put(setting.getProperty(), setting.getValue());
            }
        }

        Locale[] localeList = Locale.getAvailableLocales();
        Map<String, String> localeStringList = new TreeMap<String, String>();
        for (int x = 0; x < localeList.length; x++) {
            if (!localeList[x].toString().isEmpty()) {
                localeStringList.put(localeList[x].toString(), localeList[x].toString() + " - " +localeList[x].getDisplayName(LocaleContextHolder.getLocale()));
            } else {
                localeStringList.put("", "");
            }
        }

        map.addAttribute("serverTZ", TimeZoneUtil.getServerTimeZoneID());
        map.addAttribute("timezones", TimeZoneUtil.getList());
        map.addAttribute("localeList", localeStringList);
        map.addAttribute("settingMap", settingMap);
        map.addAttribute("domainWhitelistRules", ApiAccessControlUtil.parseRules(settingMap.get("jsonpWhitelistRules")));
        map.addAttribute("ipWhitelistRules", ApiAccessControlUtil.parseRules(settingMap.get("jsonpIPWhitelistRules")));

        // additional UserSecurity settings
        UserSecurity us = DirectoryUtil.getUserSecurity();
        map.addAttribute("userSecurity", us);
        
        // userviews to select app center
        boolean appExists = false;
        String defaultUserview = settingMap.getOrDefault("defaultUserview", "");
        Collection<UserviewDefinition> userviewDefinitionList = new ArrayList<UserviewDefinition>();
        Collection<AppDefinition> appDefinitionList = appDefinitionDao.findPublishedApps("name", Boolean.FALSE, null, null);
        for (Iterator<AppDefinition> i = appDefinitionList.iterator(); i.hasNext();) {
            AppDefinition appDef = i.next();
            // load through the DAO instead of walking the lazy collection of a detached AppDefinition,
            // and attach the owning AppDefinition so the view never has to resolve a lazy proxy
            Collection<UserviewDefinition> appUserviewDefinitionList = userviewDefinitionDao.getUserviewDefinitionList(null, appDef, "name", Boolean.FALSE, null, null);
            if (appUserviewDefinitionList != null) {
                for (UserviewDefinition userviewDef : appUserviewDefinitionList) {
                    userviewDef.setAppDefinition(appDef);
                }
                userviewDefinitionList.addAll(appUserviewDefinitionList);
            }
            if (!appExists && defaultUserview.startsWith(appDef.getId())) {
                appExists = true;
            }
        }
        map.addAttribute("userviewDefinitionList", userviewDefinitionList);
        // ensuring that the select box is empty if no app is published
        map.addAttribute("appExists", appExists);
        return "console/setting/general";
    }

    // Returns a login hash usable for master login, derived from the stored master password when the masked value
    // is sent, so it is POST only (checked by CSRFGuard, and the password stays out of URLs) and never JSONP.
    @RequestMapping(value = "/console/setting/general/loginHash", method = RequestMethod.POST)
    public void loginHash(Writer writer, @RequestParam(value = "callback", required = false) String callback, @RequestParam("username") String username, @RequestParam("password") String password) throws JSONException, IOException {
        if (SetupManager.SECURE_VALUE.equals(password)) {
            password = setupManager.getSettingValue(SetupManager.MASTER_LOGIN_PASSWORD);
            password = SecurityUtil.decrypt(password);
        }
        
        User user = new User();
        user.setUsername(username);
        user.setPassword(StringUtil.md5Base16(password));
        JSONObject jsonObject = new JSONObject();
        jsonObject.accumulate("hash", user.getLoginHash());

        AppUtil.writeJson(writer, jsonObject, null);
    }

    @RequestMapping("/console/setting/general/changeSystemThemeAutomatically")
    public void changeSystemThemeAutomatically(HttpServletRequest httpRequest, Writer writer, @RequestParam(value = "callback", required = false) String callback, @RequestParam("deviceTheme") String deviceTheme) throws JSONException, IOException {
        HttpSession session = httpRequest.getSession();
        if (session != null) {
            session.setAttribute("systemDeviceTheme", deviceTheme);
        }

        JSONObject jsonObject = new JSONObject();
        jsonObject.accumulate("success", "Theme has been changed to" +  deviceTheme + "successfully");

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    /**
     * General settings that stay under platform control in virtual-host (cloud) mode, so a tenant
     * administrator cannot set them: the shared data path, the designer web URL, and the Glowroot
     * URL, which the APM proxy fetches from the shared server.
     */
    static boolean isPlatformOnlySetting(String paramName) {
        return "dataFileBasePath".equals(paramName) || "designerwebBaseUrl".equals(paramName) || "glowrootUrl".equals(paramName);
    }

    @RequestMapping(value = "/console/setting/general/submit", method = RequestMethod.POST)
    public String consoleSettingGeneralSubmit(HttpServletRequest request, ModelMap map) {
        boolean localeChanged = false;
        
        List<String> settingsIsNotNull = new ArrayList<String>();

        List<String> booleanSettingsList = new ArrayList<String>();
        booleanSettingsList.add("enableNtlm");
        booleanSettingsList.add("rightToLeft");
        booleanSettingsList.add("enableUserLocale");
        booleanSettingsList.add("dateFormatFollowLocale");
        booleanSettingsList.add("datepickerFollowLocale");
        booleanSettingsList.add("disableWebConsole");
        booleanSettingsList.add("disablePerformanceAnalyzer");
        booleanSettingsList.add("disableListRenderHtml");
        booleanSettingsList.add("useDomainFineControl");
        booleanSettingsList.add("useIpFineControl");
        
        boolean refreshPlugins = false;
        boolean landingPageRejected = false;

        //request params
        Enumeration e = request.getParameterNames();
        while (e.hasMoreElements()) {
            String paramName = (String) e.nextElement();
            String paramValue = request.getParameter(paramName);
            
            if ("OWASP-CSRFTOKEN".equals(paramName)) {
                continue;
            }

            // keep the stored value: this one would make the index page redirect to itself
            if ("landingPage".equals(paramName) && LandingPageResolver.isSelfRedirecting(paramValue, request.getContextPath(), request.getServerName())) {
                LogUtil.warn(getClass().getName(), "Landing Page \"" + paramValue.replaceAll("[\\r\\n]", "") + "\" was not saved: it leads back to the index page and would cause an endless redirect.");
                landingPageRejected = true;
                continue;
            }

            if (booleanSettingsList.contains(paramName)) {
                settingsIsNotNull.add(paramName);
                paramValue = "true";
            }

            Setting setting = setupManager.getSettingByProperty(paramName);
            if (setting == null) {
                setting = new Setting();
                setting.setProperty(paramName);
            }
            
            if ("dataFileBasePath".equals(paramName)) {
                String orgValue = (setting.getValue() != null)?setting.getValue():"";
                if (!orgValue.equals(paramValue)) {
                    refreshPlugins = true;
                }
            }
            
            if (SetupManager.MASTER_LOGIN_PASSWORD.equals(paramName) || SetupManager.SMTP_PASSWORD.equals(paramName) || "smtpStorepass".equals(paramName)) {
                if (!SetupManager.SECURE_VALUE.equals(paramValue)) {
                    setting.setValue(SecurityUtil.encrypt(paramValue));
                }
            } else {
                
                //check for locale changes
                if ("systemLocale".equals(paramName) && !paramValue.equals(setting.getValue())) {
                    localeChanged = true;
                }
                
                setting.setValue(paramValue);
            }
            
            if (HostManager.isVirtualHostEnabled() && isPlatformOnlySetting(paramName)) {
                setting.setValue("");
            }
            
            setupManager.saveSetting(setting);
            
            //only run it after saved the value, workflow manager do check the value before run the migration
            if ("deleteProcessOnCompletion".equals(paramName) && "archive".equals(paramValue) && !"archive".equals(setting.getOriginalValue())) {
                workflowManager.internalMigrateProcessHistories();
            }
        }

        for (String s : booleanSettingsList) {
            if (!settingsIsNotNull.contains(s)) {
                Setting setting = setupManager.getSettingByProperty(s);
                if (setting == null) {
                    setting = new Setting();
                    setting.setProperty(s);
                }
                setting.setValue("false");
                setupManager.saveSetting(setting);
            }
        }
        
        //only reset the locale when setting changed
        if (localeChanged) {
            ((LocalLocaleResolver) localeResolver).reset(request);
        }
        
        if (refreshPlugins) {
            pluginManager.refresh();
        } else {
            pluginManager.clearCache();
        }
        workflowManager.internalUpdateDeadlineChecker();
        FileStore.updateFileSizeLimit();

        return "redirect:/web/console/setting/general" + (landingPageRejected ? "?landingPageError=true" : "");
    }

    @RequestMapping("/console/setting/datasource")
    public String consoleSettingDatasource(ModelMap map) {
        Map<String, String> settingMap = new HashMap<String, String>();

        Properties properties = DynamicDataSourceManager.getProperties();
        for (Object key : properties.keySet()) {
            if (!DynamicDataSourceManager.SECURE_FIELD.equals(key)) {
                settingMap.put(key.toString(), properties.getProperty(key.toString()));
            } else {
                settingMap.put(key.toString(), DynamicDataSourceManager.SECURE_VALUE);
            }
        }

        map.addAttribute("settingMap", settingMap);
        map.addAttribute("profileList", DynamicDataSourceManager.getProfileList());
        map.addAttribute("currentProfile", DynamicDataSourceManager.getCurrentProfile());

        return "console/setting/datasource";
    }

    @RequestMapping("/console/setting/directory")
    public String consoleSettingDirectory(ModelMap map, HttpServletRequest request) {
        Collection<Setting> settingList = setupManager.getSettingList("", null, null, null, null);

        Map<String, String> settingMap = new HashMap<String, String>();
        for (Setting setting : settingList) {
            settingMap.put(setting.getProperty(), setting.getValue());
        }

        //get directory manager plugin list
        Collection<Plugin> pluginList = pluginManager.list(DirectoryManagerPlugin.class);
        String className = "";
        boolean isDmConfigurable = true;
        boolean isOverridden = DirectoryUtil.isOverridden();
        if (isOverridden) {
            className = DirectoryUtil.getOverriddenDirectoryManagerClassName();
        } else if (settingMap.get("directoryManagerImpl") != null) {
            className = settingMap.get("directoryManagerImpl");
        } else {
            isDmConfigurable = false;
        }
        
        if (className != null && !className.isEmpty()) {
            Plugin plugin = pluginManager.getPlugin(className);
            if (plugin != null) {
                map.addAttribute("directoryManagerName", plugin.getI18nLabel());
            }
        }

        map.addAttribute("isDmConfigurable", isDmConfigurable);
        map.addAttribute("isOverridden", isOverridden);
        map.addAttribute("overriddenDmClassName", className);
        map.addAttribute("settingMap", settingMap);
        map.addAttribute("directoryManagerPluginList", pluginList);
        map.addAttribute("isEnterprise", AppUtil.isEnterprise());

        // Get beans for IdP and MFA if available, and checks whether idpMfa.jsp exists
        map.addAttribute("IdentityProviderManager", IdpMfaUtil.getIdpManager());
        map.addAttribute("MfaManager", IdpMfaUtil.getMfaManager());
        boolean hasIdpMfaPage = false;
        try {
            hasIdpMfaPage = request.getServletContext().getResource("/WEB-INF/jsp/console/setting/idpMfa.jsp") != null;
        } catch (Exception e) {
            LogUtil.warn(getClass().getName(), "Encountered " + e.getClass().getName() + " during rendering directoryManager settings page: " + e.getMessage());
        }
        map.addAttribute("hasIdpMfaPage", hasIdpMfaPage);

        return "console/setting/directoryManager";
    }

    @RequestMapping(value = "/console/setting/directoryManagerImpl/remove", method = RequestMethod.POST)
    public void consoleSettingDirectoryManagerImplRemove() {
        setupManager.deleteSetting("directoryManagerImpl");
        setupManager.deleteSetting("directoryManagerImplProperties");
    }

    @RequestMapping("/console/setting/directoryManagerImpl/select")
    public String consoleSettingDirectoryManagerImplSelect(ModelMap map) {
        return "console/setting/dmSelect";
    }

    @GetMapping("/console/setting/directoryManagerImpl/list")
    public void consoleSettingDirectoryManagerImplList(Writer writer, HttpServletResponse response) throws IOException {
        Collection<Plugin> plugins = pluginManager.list(DirectoryManagerPlugin.class);
        if (plugins.isEmpty()) {
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
        }
        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());

        // add default DM
        Map<String, String> map = new HashMap<>();
        map.put("directoryManagerImpl", "default");
        map.put("name", "Default");
        map.put("description", "Default directory manager implementation");
        map.put("version", "");
        jsonObject.append("data", map);

        // add plugin DMs
        for (Plugin plugin : plugins) {
            map = new HashMap<>();
            map.put("directoryManagerImpl", ClassUtils.getUserClass(plugin).getName());
            map.put("name", plugin.getName());
            map.put("description", plugin.getDescription());
            map.put("version", plugin.getVersion());
            jsonObject.append("data", map);
        }
        jsonObject.put("total", plugins.size());
        jsonObject.put("start", 0);
        jsonObject.write(writer);
    }

    @RequestMapping("/console/setting/directoryManagerImpl/config")
    public String consoleSettingDirectoryManagerImplConfig(ModelMap map, @RequestParam("directoryManagerImpl") String directoryManagerImpl, HttpServletRequest request) throws IOException {
        directoryManagerImpl = SecurityUtil.validateStringInput(directoryManagerImpl);
        Plugin plugin = pluginManager.getPlugin(directoryManagerImpl);
        
        if (plugin != null) {
            String properties = "";
            if (directoryManagerImpl != null && directoryManagerImpl.equals(DirectoryUtil.getOverriddenDirectoryManagerClassName())) {
                properties = setupManager.getSettingValue(DirectoryUtil.CUSTOM_IMPL_PROPERTIES);
            } else {
                properties = setupManager.getSettingValue(DirectoryUtil.IMPL_PROPERTIES);
            }
            String activeDirectoryManagerImpl = setupManager.getSettingValue("directoryManagerImpl");
            if (activeDirectoryManagerImpl == null || !directoryManagerImpl.equals(activeDirectoryManagerImpl)) {
                properties = "";
            }

            String propertiseValue = properties;
            if (propertiseValue != null && !propertiseValue.isEmpty()) {
                propertiseValue = PropertyUtil.parsePluginProperties(propertiseValue).toString();
            }
            map.addAttribute("properties", PropertyUtil.propertiesJsonLoadProcessing(propertiseValue));

            if (plugin instanceof PropertyEditable) {
                PropertyEditable pe = (PropertyEditable) plugin;
                map.addAttribute("propertyEditable", pe);
                map.addAttribute("propertiesDefinition", PropertyUtil.injectHelpLink(plugin.getHelpLink(), pe.getPropertyOptions()));
            } else {
                map.addAttribute("propertiesDefinition", PropertyUtil.getConvertedPropertyOptions(plugin));
            }

            map.addAttribute("plugin", plugin);

            String url = request.getContextPath() + "/web/console/setting/directoryManagerImpl/config/submit?id=" + StringEscapeUtils.escapeHtml(directoryManagerImpl);
            map.addAttribute("actionUrl", url);
            
            return "console/plugin/pluginConfig";
        } else {
            return "error404";
        }
    }

    @RequestMapping(value = "/console/setting/directoryManagerImpl/config/submit", method = RequestMethod.POST)
    public String consoleSettingDirectoryManagerImplConfigSubmit(ModelMap map, @RequestParam("id") String id, @RequestParam(value = "pluginProperties", required = false) String pluginProperties, HttpServletRequest request, HttpServletResponse response) throws IOException {
        if ("default".equals(id)) {
            try {
                consoleSettingDirectoryManagerImplRemove();
                response.setStatus(HttpServletResponse.SC_OK);
            } catch (Exception e) {
                LogUtil.error(getClass().getName(), e, "Error changing directory manager to default.");
                response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
            }
            return null;
        }

        Plugin plugin = (Plugin) pluginManager.getPlugin(id);

        String settingName = "";
        if (id != null && id.equals(DirectoryUtil.getOverriddenDirectoryManagerClassName())) {
            settingName = DirectoryUtil.CUSTOM_IMPL_PROPERTIES;
        } else {
            settingName = DirectoryUtil.IMPL_PROPERTIES;
        }
        
        //save plugin
        Setting setting = setupManager.getSettingByProperty("directoryManagerImpl");
        if (setting == null) {
            setting = new Setting();
            setting.setProperty("directoryManagerImpl");
        }
        setting.setValue(id);
        setupManager.saveSetting(setting);

        Setting propertySetting = setupManager.getSettingByProperty(settingName);
        if (propertySetting == null) {
            propertySetting = new Setting();
            propertySetting.setProperty(settingName);
        }

        if (pluginProperties == null) {
            //request params
            Map<String, String> propertyMap = new HashMap();
            Enumeration<String> e = request.getParameterNames();
            while (e.hasMoreElements()) {
                String paramName = e.nextElement();

                if (!paramName.startsWith("param_")) {
                    String[] paramValue = (String[]) request.getParameterValues(paramName);
                    propertyMap.put(paramName, CsvUtil.getDeliminatedString(paramValue));
                }
            }

            // form csv properties
            StringWriter sw = new StringWriter();
            try {
                CSVWriter writer = new CSVWriter(sw);
                Iterator it = propertyMap.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<String, String> pairs = (Map.Entry) it.next();
                    writer.writeNext(new String[]{pairs.getKey(), pairs.getValue()});
                }
                writer.close();
            } catch (Exception ex) {
                LogUtil.error(getClass().getName(), ex, "");
            }
            String pluginProps = sw.toString();
            propertySetting.setValue(pluginProps);
        } else {
            propertySetting.setValue(PropertyUtil.propertiesJsonStoreProcessing(propertySetting.getValue(), pluginProperties));
        }
        setupManager.saveSetting(propertySetting);

        String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
        String url = contextPath + "/web/console/setting/directory";
        map.addAttribute("url", url);
        return "console/dialogClose";
    }

    @RequestMapping("/console/setting/plugin")
    public String consoleSettingPlugin(ModelMap map) {
        map.addAttribute("pluginType", getPluginType());
        map.addAttribute("hasConfigurablePlugin", pluginManager.hasConfigurablePlugins());
        return "console/setting/plugin";
    }

    @RequestMapping("/console/setting/plugin/details")
    public String consoleSettingPluginDetails(ModelMap map, HttpServletResponse response, @RequestParam(value = "pluginClass") String className) throws IOException {
        String title = null;

        //try retrieve plugin label from marketplace
        List<String> links = MarketplaceUtil.pluginClassToMarketplaceLink(List.of(className));
        if (links != null && !links.isEmpty() && !links.get(0).equals(className)) {
            title = StringUtil.stripAllHtmlTag(links.get(0));
        } else {
            //if not found, get it from plugin bundle

            Map<String, Object> list = pluginManager.getInstalledBundles(null, List.of(className), false);
            if (list != null && !list.isEmpty()) {
                Map data = (Map) list.values().iterator().next();
                title = (data.containsKey("label"))?data.get("label").toString():null;
            }
        }

        if (title == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }

        map.addAttribute("title", title);
        map.addAttribute("pluginType", getPluginType());
        map.addAttribute("pluginClass", SecurityUtil.validateStringInput(className));
        return "console/setting/pluginDetails";
    }

    @RequestMapping(value = "/console/setting/plugin/refresh", method = RequestMethod.POST)
    public void consoleSettingPluginRefresh(Writer writer) {
        pluginManager.refresh();
    }

    @RequestMapping("/console/setting/plugin/upload")
    public String consoleSettingPluginUpload() {
        return "console/setting/pluginUpload";
    }

    @RequestMapping(value = "/console/setting/plugin/upload/submit", method = RequestMethod.POST)
    public String consoleSettingPluginUploadSubmit(ModelMap map, HttpServletRequest request) throws IOException {
        MultipartFile pluginFile;
        String jarname = "";
        try {
            pluginFile = FileStore.getFile("pluginFile");
        } catch (FileLimitException e) {
            map.addAttribute("errorMessage", ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()}));
            return "console/setting/pluginUpload";
        }

        InputStream in = null;
        try {
            in = pluginFile.getInputStream();
            jarname = pluginFile.getOriginalFilename();
            
            if (!jarname.endsWith(".jar")) {
                String errorMessage = ResourceBundleUtil.getMessage("console.setting.plugin.error.invalidJar", "The uploaded file is not a valid plugin JAR. Please verify the file and try again.");
                map.addAttribute("errorMessage", errorMessage != null ? errorMessage : "The uploaded file is not a valid plugin JAR. Please verify the file and try again.");
                return "console/setting/pluginUpload";
            } else {
                pluginManager.upload(jarname, in);
            }
        } catch (PluginException e) {
            String errorMessage = e.getMessage();
            if (errorMessage == null || errorMessage.isEmpty()) {
                errorMessage = ResourceBundleUtil.getMessage("console.setting.plugin.error.installFailed", "The plugin could not be installed. Please verify that it is a valid Joget plugin and that all required dependencies are available.");
            }
            map.addAttribute("errorMessage", errorMessage != null ? errorMessage : "The plugin could not be installed. Please verify that it is a valid Joget plugin and that all required dependencies are available.");
            LogUtil.warn(ConsoleWebPlugin.class.getName(), errorMessage + " : " + jarname);
            return "console/setting/pluginUpload";
        } catch (Exception e) {
            String errorMessage = ResourceBundleUtil.getMessage("console.setting.plugin.error.invalidJar", "The uploaded file is not a valid plugin JAR. Please verify the file and try again.");
            map.addAttribute("errorMessage", errorMessage != null ? errorMessage : "The uploaded file is not a valid plugin JAR. Please verify the file and try again.");
            LogUtil.warn(ConsoleWebPlugin.class.getName(), errorMessage + " : " + jarname);
            return "console/setting/pluginUpload";
        } finally {
            if (in != null) {
                in.close();
            }
        }
        
        auditTrailManager.addAuditTrail(PluginManager.class.getName(), "installPlugin", jarname, null, null, null);
        LogUtil.info(PluginManager.class.getName(), workflowUserManager.getCurrentUsername() + " installed plugin (" + jarname + ").");
        
        String url = request.getContextPath() + "/web/console/setting/plugin";
        map.addAttribute("url", url);
        return "console/dialogClose";
    }

    @RequestMapping(value = "/console/setting/plugin/uninstall", method = RequestMethod.POST)
    public String consoleSettingPluginUninstall(ModelMap map, @RequestParam("selectedPlugins") String selectedPlugins) {
        StringTokenizer strToken = new StringTokenizer(selectedPlugins, ",");
        Set<String> uninstalledJars = new HashSet<String>();
        while (strToken.hasMoreTokens()) {
            String pluginClassName = (String) strToken.nextElement();
            String jar = pluginManager.getJarFileName(pluginClassName);
            if (jar != null) {
                uninstalledJars.add(jar);
                pluginManager.uninstall(pluginClassName);
            }
        }
        if (!uninstalledJars.isEmpty()) {
            String plugins = StringUtils.join(uninstalledJars, ", ");
            auditTrailManager.addAuditTrail(PluginManager.class.getName(), "uninstallPlugin", plugins, null, null, null);
            LogUtil.info(PluginManager.class.getName(), workflowUserManager.getCurrentUsername() + " uninstalled plugin (" + plugins + ").");
        }
        return "redirect:/web/console/setting/plugin";
    }

    @RequestMapping(value="/console/setting/plugin/download")
    public void downloadPlugin(HttpServletResponse response,
                               @RequestParam(value = "filename") String filename) throws IOException {
        try {
            filename = SecurityUtil.normalizedFileName(filename);
        } catch (Exception e) {
            response.sendError(HttpServletResponse.SC_BAD_REQUEST);
            return;
        }

        File pluginFile = new File(new File(SetupManager.getBaseDirectory(), "app_plugins"), filename);
        if (!pluginFile.isFile()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }

        String mimeType = URLConnection.guessContentTypeFromName(filename);
        response.setContentType(mimeType != null ? mimeType : "application/octet-stream");
        response.setHeader("Content-Disposition", "attachment; filename=\"" + pluginFile.getName() + "\"");
        response.setContentLengthLong(pluginFile.length());

        try (FileInputStream fis = new FileInputStream(pluginFile);
             OutputStream os = response.getOutputStream()) {
            byte[] buffer = new byte[4096];
            int bytesRead;
            while ((bytesRead = fis.read(buffer)) != -1) {
                os.write(buffer, 0, bytesRead);
            }
            os.flush();
        } catch (IOException e) {
            LogUtil.error(ConsoleWebController.class.getName(), e, "Error downloading plugin: " + filename);
            throw e;
        }
    }

    @RequestMapping("/console/setting/plugin/config")
    public String consoleSettingPluginConfig(ModelMap map, HttpServletRequest request, HttpServletResponse response, @RequestParam("id") String id, @RequestParam(required = false) String pluginProperties) throws UnsupportedEncodingException, IOException {
        Plugin plugin = pluginManager.getPlugin(id);
        
        if (plugin == null || !(plugin instanceof SystemConfigurablePlugin)) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return null;
        }
        
        Setting setting = setupManager.getSettingByProperty("plugin_config_" + id);
        if (setting != null && setting.getValue() != null) {
            map.addAttribute("properties", PropertyUtil.propertiesJsonLoadProcessing(setting.getValue()));
        }

        if (plugin instanceof PropertyEditable) {
            PropertyEditable pe = (PropertyEditable) plugin;
            map.addAttribute("propertyEditable", pe);
            map.addAttribute("propertiesDefinition", PropertyUtil.injectHelpLink(plugin.getHelpLink(), pe.getPropertyOptions()));
        }
        
        if ("POST".equalsIgnoreCase(request.getMethod()) && pluginProperties != null) {
            if (setting == null) {
                setting = new Setting();
                setting.setProperty("plugin_config_" + id);
            }
            
            pluginProperties = PropertyUtil.propertiesJsonStoreProcessing(setting.getValue(), pluginProperties);
            
            setting.setValue(pluginProperties);
            setupManager.saveSetting(setting);
            
            return "console/apps/dialogClose";
        } else {
            String url = request.getContextPath() + "/web/console/setting/plugin/config?id=" + ClassUtils.getUserClass(plugin).getName();

            map.addAttribute("plugin", plugin);
            map.addAttribute("actionUrl", url);

            return "console/plugin/pluginConfig";
        }
    }

    @RequestMapping("/console/setting/message")
    public String consoleSettingMessage(ModelMap map) {
        map.addAttribute("localeList", getSortedLocalList());
        return "console/setting/message";
    }

    @RequestMapping("/console/setting/message/export")
    public String consoleSettingMessageExport(ModelMap map) {
        map.addAttribute("localeList", rbmDao.getLocaleList());

        ResourceBundleMessage message = new ResourceBundleMessage();
        map.addAttribute("message", message);
        return "console/setting/messageExport";
    }

    @RequestMapping(value = "/console/setting/message/export/submit", method = RequestMethod.POST)
    public String consoleSettingMessageExportSubmit(ModelMap map, HttpServletResponse response, @RequestParam("locale") String locale) throws IOException {
        Collection<String> locales = rbmDao.getLocaleList();

        if (locale == null || locale.isEmpty() || !locales.contains(locale)) {
            Collection<String> errors = new ArrayList<>();
            errors.add(ResourceBundleUtil.getMessage("console.setting.message.export.error"));
            map.addAttribute("errors", errors);

            return "console/setting/messageExport";
        } else {
            ServletOutputStream output = null;
            try {
                locale = SecurityUtil.validateStringInput(locale);
                String filename = locale + ".po";
                response.setContentType("text/plain; charset=utf-8");
                response.addHeader("Content-Disposition", "attachment; filename=" + filename);
                output = response.getOutputStream();
                ResourceBundleUtil.exportPO(locale, output);
            } catch (Exception ex) {
                LogUtil.error(getClass().getName(), ex, "");
            } finally {
                if (output != null) {
                    output.flush();
                }
            }

            return "console/dialogClose";
        }
    }

    @RequestMapping("/console/setting/message/create")
    public String consoleSettingMessageCreate(ModelMap map) {
        map.addAttribute("localeList", getSortedLocalList());

        ResourceBundleMessage message = new ResourceBundleMessage();
        map.addAttribute("message", message);
        return "console/setting/messageCreate";
    }

    @RequestMapping("/console/setting/message/edit/(*:id)")
    public String consoleSettingMessageEdit(ModelMap map, @RequestParam("id") String id) {
        ResourceBundleMessage message = rbmDao.getMessageById(id);
        map.addAttribute("message", message);
        return "console/setting/messageEdit";
    }

    @RequestMapping(value = "/console/setting/message/submit/(*:action)", method = RequestMethod.POST)
    public String consoleSettingMessageSubmit(ModelMap map, @RequestParam("action") String action, @ModelAttribute("message") ResourceBundleMessage message, BindingResult result) {
        // validation
        validator.validate(message, result);

        boolean invalid = result.hasErrors();
        if (!invalid) {
            // check error
            Collection<String> errors = new ArrayList<String>();

            if ("create".equals(action)) {
                // check exist
                if (rbmDao.getMessage(message.getKey(), message.getLocale()) != null) {
                    errors.add("console.app.message.error.label.exists");
                } else {
                    rbmDao.saveOrUpdate(message);
                    invalid = false;
                }
            } else {
                ResourceBundleMessage o = rbmDao.getMessageById(message.getId());
                o.setMessage(message.getMessage());
                rbmDao.saveOrUpdate(o);
                invalid = false;
            }

            if (!errors.isEmpty()) {
                map.addAttribute("errors", errors);
                invalid = true;
            }
        }

        if (invalid) {
            map.addAttribute("message", message);
            if ("create".equals(action)) {
                map.addAttribute("localeList", getSortedLocalList());
                return "console/setting/messageCreate";
            } else {
                return "console/setting/messageEdit";
            }
        } else {
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath + "/web/console/setting/message";
            map.addAttribute("url", url);
            return "console/dialogClose";
        }
    }

    @RequestMapping("/json/console/setting/message/list")
    public void consoleSettingMessageListJson(Writer writer, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "filter", required = false) String filterString, @RequestParam(value = "locale", required = false) String locale, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {

        String condition = "";
        List<String> param = new ArrayList<String>();

        if (locale != null && locale.trim().length() != 0) {
            condition += "e.locale = ? ";
            param.add(locale);
        }

        if (filterString != null && filterString.trim().length() != 0) {
            if (!condition.isEmpty()) {
                condition += " and";
            }
            condition += " (e.key like ? or e.message like ?)";
            param.add("%" + filterString + "%");
            param.add("%" + filterString + "%");
        }

        if (condition.length() > 0) {
            condition = "WHERE " + condition;
        }

        List<ResourceBundleMessage> messageList = rbmDao.getMessages(condition, param.toArray(new String[param.size()]), sort, desc, start, rows);
        Long count = rbmDao.count(condition, param.toArray(new String[param.size()]));

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        if (messageList != null && messageList.size() > 0) {
            for (ResourceBundleMessage message : messageList) {
                Map data = new HashMap();
                data.put("id", message.getId());
                data.put("key", message.getKey());
                data.put("locale", message.getLocale());
                data.put("message", message.getMessage());
                jsonObject.append("data", data);
            }
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);

        AppUtil.writeJson(writer, jsonObject, callback);
    }

    @RequestMapping(value = "/console/setting/message/delete", method = RequestMethod.POST)
    public String consoleSettingMessageDelete(@RequestParam(value = "ids") String ids) {
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            ResourceBundleMessage o = rbmDao.getMessageById(id);
            rbmDao.delete(o);
        }
        return "console/dialogClose";
    }

    @RequestMapping("/console/setting/message/import")
    public String consoleSettingMessageImport(ModelMap map) {
        map.addAttribute("localeList", getSortedLocalList());
        return "console/setting/messageImport";
    }

    @RequestMapping(value = "/console/setting/message/import/submit", method = RequestMethod.POST)
    public String consoleSettingMessagePOFileUpload(ModelMap map) throws Exception {
        Setting setting = setupManager.getSettingByProperty("systemLocale");
        String systemLocale = (setting != null) ? setting.getValue() : null;
        if (systemLocale == null || systemLocale.equalsIgnoreCase("")) {
            systemLocale = "en_US";
        }
        
        String errorMsg = null;
        MultipartFile multiPartfile = null;
        
        try {
            multiPartfile = FileStore.getFile("localeFile");
        } catch (FileLimitException e) {
            errorMsg = ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()});
        }

        if (multiPartfile != null) {
            try {
                ResourceBundleUtil.POFileImport(multiPartfile, systemLocale);
            } catch (IOException e) {
                errorMsg = ResourceBundleUtil.getMessage("console.setting.message.import.error.invalidPoFile");
            }
        }
        
        if (errorMsg != null) {
            map.addAttribute("errorMessage", errorMsg);
            map.addAttribute("localeList", getSortedLocalList());
            return "console/setting/messageImport";
        }
        
        String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
        String url = contextPath + "/web/console/setting/message";
        map.addAttribute("url", url);
        return "console/dialogClose";
    }

    @RequestMapping("/console/monitor/running")
    public String consoleMonitorRunning(ModelMap map) {
        Collection<AppDefinition> appDefinitionList = appDefinitionDao.findLatestVersions(null, null, null, "name", false, null, null);
        map.addAttribute("appDefinitionList", appDefinitionList);
        return "console/monitor/running";
    }

    @RequestMapping("/json/console/monitor/running/list")
    public void consoleMonitorRunningListJson(Writer writer, @RequestParam(value = "appId", required = false) String appId, @RequestParam(value = "processId", required = false) String processId, @RequestParam(value = "processName", required = false) String processName, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "recordId", required = false) String recordId, @RequestParam(value = "requester", required = false) String requester, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {
        if ("startedTime".equals(sort)) {
            sort = "Started";
        } else if ("createdTime".equals(sort)) {
            sort = "Created";
        }

        Collection<WorkflowProcess> processList = workflowManager.getRunningProcessList(appId, processId, processName, version, recordId, requester, sort, desc, start, rows);
        int count = workflowManager.getRunningProcessSize(appId, processId, processName, version, recordId, requester);

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        for (WorkflowProcess workflowProcess : processList) {
            double serviceLevelMonitor = workflowManager.getServiceLevelValue(workflowProcess.getStartedTime(), workflowProcess.getFinishTime(), workflowProcess.getDue());

            Map data = new HashMap();
            data.put("recordId", workflowProcess.getRecordId());
            data.put("id", workflowProcess.getInstanceId());
            data.put("name", workflowProcess.getName());
            data.put("state", workflowProcess.getState());
            data.put("version", workflowProcess.getVersion());
            data.put("startedTime", TimeZoneUtil.convertToTimeZone(workflowProcess.getStartedTime(), null, AppUtil.getAppDateFormat()));
            data.put("requesterId", workflowProcess.getRequesterId());
            data.put("due", workflowProcess.getDue() != null ? TimeZoneUtil.convertToTimeZone(workflowProcess.getDue(), null, AppUtil.getAppDateFormat()) : "-");

            data.put("serviceLevelMonitor", WorkflowUtil.getServiceLevelIndicator(serviceLevelMonitor));

            jsonObject.append("data", data);
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);
        jsonObject.write(writer);
    }

    @RequestMapping("/console/monitor/running/process/view/(*:id)")
    public String consoleMonitorRunningProcess(ModelMap map, @RequestParam("id") String processId) {
        WorkflowProcess wfProcess = workflowManager.getRunningProcessById(processId);

        double serviceLevelMonitor = workflowManager.getServiceLevelMonitorForRunningProcess(processId);

        map.addAttribute("serviceLevelMonitor", WorkflowUtil.getServiceLevelIndicator(serviceLevelMonitor));

        WorkflowProcess trackWflowProcess = workflowManager.getRunningProcessInfo(processId);
        map.addAttribute("wfProcess", wfProcess);
        map.addAttribute("trackWflowProcess", trackWflowProcess);
        
        String recordId = wfProcess.getInstanceId();
        WorkflowProcessLink link = workflowManager.getWorkflowProcessLink(recordId);
        if (link != null) {
            recordId = link.getOriginProcessId();
        }
        map.addAttribute("recordId", recordId);

        AppDefinition appDef = appService.getAppDefinitionWithProcessDefId(wfProcess.getId());
        map.addAttribute("appDef", appDef);
        
        return "console/monitor/runningProcess";
    }

    @RequestMapping(value = "/console/monitor/running/process/abort/(*:id)", method = RequestMethod.POST)
    public String consoleMonitorRunningProcessAbort(ModelMap map, @RequestParam("id") String processId) {
        appService.getAppDefinitionForWorkflowProcess(processId);
        workflowManager.processAbort(processId);
        return "console/dialogClose";
    }

    @RequestMapping(value = "/console/monitor/running/process/reevaluate/(*:id)", method = RequestMethod.POST)
    public String consoleMonitorRunningProcessReevaluate(ModelMap map, @RequestParam("id") String processId) {
        appService.getAppDefinitionForWorkflowProcess(processId);
        workflowManager.reevaluateAssignmentsForProcess(processId);
        return "console/dialogClose";
    }

    @RequestMapping("/console/monitor/(*:mode)")
    public String consoleMonitorCompleted(ModelMap map, @RequestParam("mode") String mode) {
        if (!("completed".equals(mode) || "archived".equals(mode))) {
            mode = "completed";
        }
        Collection<AppDefinition> appDefinitionList = appDefinitionDao.findLatestVersions(null, null, null, "name", false, null, null);
        map.addAttribute("appDefinitionList", appDefinitionList);
        map.addAttribute("mode", mode);
        
        if ("completed".equals(mode)) {
            map.addAttribute("hasNonArchivedProcessData", AppUtil.hasNonArchivedProcessData());
        }
        
        return "console/monitor/completed";
    }
    
    @RequestMapping(value = "/console/monitor/completed/process/archive", method = RequestMethod.POST)
    public String consoleMonitorCompletedProcessArchive() {
        Setting setting = setupManager.getSettingByProperty("deleteProcessOnCompletion");
        if (setting == null) {
            setting = new Setting();
            setting.setProperty("deleteProcessOnCompletion");
        }
        setting.setValue("archive");
        setupManager.saveSetting(setting);
        workflowManager.internalMigrateProcessHistories();
        
        return "console/dialogClose";
    }
    
    @RequestMapping(value = "/json/console/monitor/completed/process/archive/(*:mode)", method = RequestMethod.POST)
    public void consoleMonitorArchivePauseResume(Writer writer, @RequestParam("mode") String mode) throws IOException {
        if ("resume".equals(mode)) {
            workflowManager.internalMigrateProcessHistories();
        } else if ("pause".equals(mode)) {
            //not using setupManager due to the value is cached
            SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
            Collection<Setting> result = setupDao.find("WHERE property = ?", new String[]{WorkflowManager.ARCHIVE_SETTING}, null, null, null, null);
            Setting status = (result.isEmpty()) ? null : result.iterator().next();
           
            if (status != null) {
                status.setValue("PAUSE");
                setupDao.saveOrUpdate(status);
            }
        }

        writer.write(Double.toString(AppUtil.getArchivedProcessStatus()));
    }

    @RequestMapping(value = "/json/console/monitor/completed/process/deleteAll/(*:mode)", method = RequestMethod.POST)
    public void consoleMonitorCompletedProcessDeleteAll(Writer writer, @RequestParam("mode") String mode) throws IOException {
        if ("resume".equals(mode) || "start".equals(mode)) {
            workflowManager.internalDeleteAllCompletedProcesses();

            if ("start".equals(mode)) {
                writer.write("1");
                return;
            }
        } else if ("pause".equals(mode) || "abort".equals(mode)) {
            //not using setupManager due to the value is cached
            SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
            Collection<Setting> result = setupDao.find("WHERE property = ?", new String[]{WorkflowManager.DELETE_ALL_COMPLETED_SETTING}, null, null, null, null);
            Setting status = (result.isEmpty()) ? null : result.iterator().next();

            if (status != null) {
                status.setValue(mode.toUpperCase());
                setupDao.saveOrUpdate(status);
            }
        } else if ("dismiss".equals(mode)) {
            SetupDao setupDao = (SetupDao) WorkflowUtil.getApplicationContext().getBean("setupDao");
            setupDao.delete(WorkflowManager.DELETE_ALL_COMPLETED_SETTING);
            setupDao.delete(WorkflowManager.DELETE_ALL_COMPLETED_PROGRESS_SETTING);
        }

        writer.write(Double.toString(AppUtil.getDeleteAllCompletedProcessesStatus()));
    }

    @RequestMapping("/json/console/monitor/(*:mode)/list")
    public void consoleMonitorCompletedListJson(Writer writer, @RequestParam("mode") String mode, @RequestParam(value = "appId", required = false) String appId, @RequestParam(value = "processId", required = false) String processId, @RequestParam(value = "processName", required = false) String processName, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "recordId", required = false) String recordId, @RequestParam(value = "requester", required = false) String requester, @RequestParam(value = "callback", required = false) String callback, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws IOException, JSONException {
        if (!("completed".equals(mode) || "archived".equals(mode))) {
            mode = "completed";
        }
        
        if ("startedTime".equals(sort)) {
            sort = "Started";
        } else if ("createdTime".equals(sort)) {
            sort = "Created";
        }

        Collection<WorkflowProcess> processList;
        int count;
        
        if (mode.equals("completed")) {
            processList = workflowManager.getCompletedProcessList(appId, processId, processName, version, recordId, requester, sort, desc, start, rows);
            count = workflowManager.getCompletedProcessSize(appId, processId, processName, version, recordId, requester);
        } else {
            processList = workflowAssignmentDao.getProcessHistories(appId, null, processId, processName, version, recordId, requester, sort, desc, start, rows);
            count = (int) workflowAssignmentDao.getProcessHistoriesSize(appId, null, processId, processName, version, recordId, requester);
        }

        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        for (WorkflowProcess workflowProcess : processList) {
            double serviceLevelMonitor = workflowManager.getServiceLevelValue(workflowProcess.getStartedTime(), workflowProcess.getFinishTime(), workflowProcess.getDue());

            Map data = new HashMap();
            data.put("recordId", workflowProcess.getRecordId());
            data.put("id", workflowProcess.getInstanceId());
            data.put("name", workflowProcess.getName());
            data.put("state", workflowProcess.getState());
            data.put("version", workflowProcess.getVersion());
            data.put("startedTime", TimeZoneUtil.convertToTimeZone(workflowProcess.getStartedTime(), null, AppUtil.getAppDateFormat()));
            data.put("requesterId", workflowProcess.getRequesterId());
            data.put("due", workflowProcess.getDue() != null ? TimeZoneUtil.convertToTimeZone(workflowProcess.getDue(), null, AppUtil.getAppDateFormat()) : "-");
            data.put("serviceLevelMonitor", WorkflowUtil.getServiceLevelIndicator(serviceLevelMonitor));

            jsonObject.append("data", data);
        }

        jsonObject.accumulate("total", count);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);
        jsonObject.write(writer);
    }

    @RequestMapping("/console/monitor/(*:mode)/process/view/(*:id)")
    public String consoleMonitorCompletedProcess(ModelMap map, @RequestParam("mode") String mode, @RequestParam("id") String processId) {
        if (!("completed".equals(mode) || "archived".equals(mode))) {
            mode = "completed";
        }
        
        WorkflowProcess wfProcess = workflowManager.getRunningProcessById(processId);
        double serviceLevelMonitor = workflowManager.getServiceLevelMonitorForRunningProcess(processId);

        map.addAttribute("serviceLevelMonitor", WorkflowUtil.getServiceLevelIndicator(serviceLevelMonitor));

        WorkflowProcess trackWflowProcess = workflowManager.getRunningProcessInfo(processId);
        map.addAttribute("wfProcess", wfProcess);
        map.addAttribute("trackWflowProcess", trackWflowProcess);
        
        String recordId = wfProcess.getInstanceId();
        WorkflowProcessLink link = workflowManager.getWorkflowProcessLink(recordId);
        if (link != null) {
            recordId = link.getOriginProcessId();
        } else if (wfProcess.getRecordId() != null) {
            recordId = wfProcess.getRecordId();
        }
        map.addAttribute("recordId", recordId);

        AppDefinition appDef = appService.getAppDefinitionWithProcessDefId(wfProcess.getId());
        if (appDef == null) {
            Long procVer = Long.parseLong(wfProcess.getVersion());
            String appId = wfProcess.getPackageId();
            Collection<AppDefinition> appDefList = appDefinitionDao.findVersions(appId, "version", true, 0, -1);
            for (AppDefinition appDefVer: appDefList) {
                Long packageVer = appDefVer.getPackageDefinition().getVersion();
                if (packageVer >= procVer) {
                    appDef = appDefVer;
                } else {
                    break;
                }
            }
        }
        map.addAttribute("appDef", appDef);
        map.addAttribute("mode", mode);
        return "console/monitor/completedProcess";
    }

    @RequestMapping(value = "/console/monitor/process/delete", method = RequestMethod.POST)
    public String consoleMonitorProcessDelete(@RequestParam(value = "ids") String ids) {
        StringTokenizer strToken = new StringTokenizer(ids, ",");
        while (strToken.hasMoreTokens()) {
            String id = (String) strToken.nextElement();
            try {
                appService.getAppDefinitionForWorkflowProcess(id);
                workflowManager.removeProcessInstance(id);
            } finally {
                AppUtil.resetAppDefinition();
            }
        }
        return "console/dialogClose";
    }

    @ExceptionHandler(AppUtil.XpdlTooLargeException.class)
    public void handleXpdlTooLarge(AppUtil.XpdlTooLargeException e, HttpServletRequest request, HttpServletResponse response) throws IOException {
        LogUtil.warn(ConsoleWebController.class.getName(), e.getDetail() + " (" + request.getRequestURI() + ")");
        response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR);
    }

    @RequestMapping("/console/monitor/process/viewGraph/(*:id)")
    public String consoleMonitorProcessViewGraph(ModelMap map, @RequestParam("id") String processId) {
        return consoleMonitorProcessGraph(map, processId, true);
    }
    
    @RequestMapping("/console/monitor/process/graph/(*:id)")
    public String consoleMonitorProcessGraph(ModelMap map, @RequestParam("id") String processId, Boolean useOldViewer) {
        // get process info
        WorkflowProcess wfProcess = workflowManager.getRunningProcessById(processId);

        if (wfProcess != null) {
            // get process xpdl
            byte[] xpdlBytes = workflowManager.getPackageContent(wfProcess.getPackageId(), wfProcess.getVersion());
            if (xpdlBytes != null) {
                String xpdl = null;

                try {
                    xpdl = new String(xpdlBytes, "UTF-8");
                } catch (Exception e) {
                    LogUtil.debug(ConsoleWebController.class.getName(), "XPDL cannot load");
                }
                
                try {
                    JSONObject jsonDef = new JSONObject();
                    String xpdlJson = AppUtil.xmlToJson(xpdl);
                    jsonDef.put("xpdl", new JSONObject(xpdlJson));
                
                    // get running activities
                    Collection<String> runningActivityIdList = new ArrayList<String>();
                    List<WorkflowActivity> activityList = (List<WorkflowActivity>) workflowManager.getActivityList(processId, 0, -1, "id", false);
                    if (activityList != null) {
                        for (WorkflowActivity wa : activityList) {
                            if (wa.getState().indexOf("open") >= 0) {
                                runningActivityIdList.add(wa.getActivityDefId());
                            }
                        }
                    }

                    String[] runningActivityIds = (String[]) runningActivityIdList.toArray(new String[0]);

                    map.addAttribute("wfProcess", wfProcess);
                    map.addAttribute("json", jsonDef.toString());
                    map.addAttribute("runningActivityIds", runningActivityIds);
                } catch (AppUtil.XpdlTooLargeException e) {
                    throw e;
                } catch (StackOverflowError e) {
                    throw AppUtil.xpdlTooLarge(e);
                } catch (Exception e) {
                    LogUtil.error(ConsoleWebController.class.getName(), e, "");
                }
            }
        }

        String viewer = (useOldViewer == null || !useOldViewer) ? "pbuilder/pviewer" : "console/monitor/processGraph";
        return viewer;
    }

    @RequestMapping("/json/console/monitor/activity/list")
    public void activityList(Writer writer, @RequestParam(value = "processId", required = false) String processId, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws JSONException {

        List<WorkflowActivity> activityList = (List<WorkflowActivity>) workflowManager.getActivityList(processId, start, rows, sort, desc);

        Integer total = workflowManager.getActivitySize(processId);
        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        for (WorkflowActivity workflowActivity : activityList) {
            double serviceLevelMonitor = workflowManager.getServiceLevelMonitorForRunningActivity(workflowActivity.getId());
            Map data = new HashMap();
            data.put("id", workflowActivity.getId());
            data.put("name", workflowActivity.getName());
            data.put("state", workflowActivity.getState());
            data.put("dateCreated", TimeZoneUtil.convertToTimeZone(workflowActivity.getCreatedTime(), null, AppUtil.getAppDateFormat()));
            data.put("serviceLevelMonitor", WorkflowUtil.getServiceLevelIndicator(serviceLevelMonitor));

            jsonObject.append("data", data);
        }

        jsonObject.accumulate("total", total);
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);
        jsonObject.write(writer);
    }

    @RequestMapping(value = "/console/monitor/(*:processStatus)/process/activity/view/(*:id)")
    public String consoleMonitorActivityView(ModelMap map, @RequestParam("processStatus") String processStatus, @RequestParam("id") String activityId) {
        WorkflowActivity wflowActivity = workflowManager.getActivityById(activityId);
        Collection<WorkflowVariable> variableList = workflowManager.getActivityVariableList(activityId);
        double serviceLevelMonitor = workflowManager.getServiceLevelMonitorForRunningActivity(activityId);
        WorkflowActivity trackWflowActivity = workflowManager.getRunningActivityInfo(activityId);

        map.addAttribute("activity", wflowActivity);
        map.addAttribute("variableList", variableList);
        map.addAttribute("serviceLevelMonitor", WorkflowUtil.getServiceLevelIndicator(serviceLevelMonitor));

        if (trackWflowActivity != null) {
            map.addAttribute("trackWflowActivity", trackWflowActivity);
            String[] assignmentUsers = trackWflowActivity.getAssignmentUsers();
            if (assignmentUsers != null && assignmentUsers.length > 0) {
                map.addAttribute("assignUserSize", assignmentUsers.length);
            }
        }

        //TODO - Show Activity Form
        //get form
//        String processDefId = wflowActivity.getProcessDefId();
//        String version = processDefId.split("#")[1];
//        Collection<ActivityForm> formList = activityFormDao.getFormByActivity(wflowActivity.getProcessDefId(), Integer.parseInt(version), wflowActivity.getActivityDefId());
//
//        if (formList != null && !formList.isEmpty()) {
//            ActivityForm form = formList.iterator().next();
//
//            if (form.getType().equals(ActivityFormDao.ACTIVITY_FORM_TYPE_SINGLE)) {
//                map.addAttribute("version", version);
//                map.addAttribute("formId", form.getFormId());
//            }
//        }

        if (!("running".equals(processStatus) || "completed".equals(processStatus) || "archived".equals(processStatus))) {
            processStatus = "completed";
        }

        map.addAttribute("processStatus", processStatus);
        return "console/monitor/activity";
    }

    @RequestMapping("/console/monitor/running/activity/reassign")
    public String consoleMonitorActivityReassign(ModelMap map, @RequestParam("state") String state, @RequestParam("processDefId") String processDefId, @RequestParam("activityId") String activityId, @RequestParam("processId") String processId) {
        map.addAttribute("activityId", activityId);
        map.addAttribute("processId", processId);
        map.addAttribute("state", state);
        map.addAttribute("processDefId", processDefId);
        Collection<Organization> organizations = null;
        if (DirectoryUtil.isExtDirectoryManager()) {
            organizations = directoryManager.getOrganizationsByFilter(null, "name", false, null, null);
        }
        map.addAttribute("organizations", organizations);

        WorkflowActivity trackWflowActivity = workflowManager.getRunningActivityInfo(activityId);
        map.addAttribute("trackWflowActivity", trackWflowActivity);

        return "console/monitor/activityReassign";
    }

    @RequestMapping("/console/monitor/sla")
    public String consoleMonitorSla(ModelMap map) {
        map.addAttribute("processDefinitionList", workflowManager.getProcessList("name", false, 0, -1, null, true, false));
        return "console/monitor/sla";
    }

    @RequestMapping("/console/monitor/audit")
    public String consoleMonitorAuditTrail(ModelMap map) {
        return "console/monitor/auditTrail";
    }

    @RequestMapping("/console/monitor/logs")
    public String consoleMonitorLogs(ModelMap map) {
        return "console/monitor/logs";
    }

    @RequestMapping("/console/monitor/log/(*:fileName)")
    public void consoleMonitorLogs(HttpServletResponse response, @RequestParam("fileName") String fileName) throws IOException {
        if (HostManager.isVirtualHostEnabled()) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
                
        ServletOutputStream stream = response.getOutputStream();

        String decodedFileName = fileName;
        try {
            decodedFileName = URLDecoder.decode(fileName, "UTF8");
        } catch (UnsupportedEncodingException e) {
            // ignore
        }

        File file = LogUtil.getTomcatLogFile(decodedFileName);
        if (file == null || file.isDirectory() || !file.exists()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        DataInputStream in = new DataInputStream(new FileInputStream(file));
        byte[] bbuf = new byte[65536];

        try {
            // set attachment filename
            response.setHeader("Content-Disposition", "attachment; filename*=UTF-8''" + URLEncoder.encode(decodedFileName, "UTF8"));

            // send output
            int length = 0;
            while ((in != null) && ((length = in.read(bbuf)) != -1)) {
                stream.write(bbuf, 0, length);
            }
        } finally {
            in.close();
            stream.flush();
            stream.close();
        }
    }

    @RequestMapping("/json/console/monitor/logs/list")
    public void consoleMonitorLogsJson(HttpServletResponse response, Writer writer, @RequestParam(value = "sort", required = false) String sort, @RequestParam(value = "desc", required = false) Boolean desc, @RequestParam(value = "start", required = false) Integer start, @RequestParam(value = "rows", required = false) Integer rows) throws JSONException, IOException {
        if (HostManager.isVirtualHostEnabled()) {
            response.sendError(HttpServletResponse.SC_FORBIDDEN);
            return;
        }
        JSONObject jsonObject = new JSONObject();
        jsonObject.put("data", new JSONArray());
        File[] files = LogUtil.tomcatLogFiles();
        List<Map> fileList = new ArrayList<Map>();

        if (files != null && files.length > 0) {
            for (File file : files) {
                if (file.isFile()) {
                    String lowercaseFN = file.getName().toLowerCase(Locale.ENGLISH);
                    Date lastModified = new Date(file.lastModified());
                    Date current = new Date();

                    if ("catalina.out".equals(lowercaseFN) || (lowercaseFN.indexOf(".log") > 0 && !lowercaseFN.startsWith("admin") && !lowercaseFN.startsWith("host-manager") && !lowercaseFN.startsWith("manager"))
                        && (lastModified.getTime() > (current.getTime() - (5*1000*60*60*24))) && file.length() > 0) {
                        Map data = new HashMap();
                        data.put("filename", file.getName());
                        data.put("filesize", file.length());
                        data.put("date", TimeZoneUtil.convertToTimeZone(new Date(file.lastModified()), null, AppUtil.getAppDateFormat()));
                        fileList.add(data);
                    }
                }
            }
        }
        
        if (sort == null || sort.isEmpty()) {
            sort = "filename";
        }
        
        PagedList<Map> pagedList = new PagedList<Map>(true, fileList, sort, desc, start, rows, fileList.size());

        for (Map file : pagedList) {
            jsonObject.append("data", file);
        }

        jsonObject.accumulate("total", fileList.size());
        jsonObject.accumulate("start", start);
        jsonObject.accumulate("sort", sort);
        jsonObject.accumulate("desc", desc);
        jsonObject.write(writer);
    }

    @RequestMapping("/console/i18n/(*:name)")
    public String consoleI18n(ModelMap map, HttpServletResponse response, @RequestParam("name") String name, @RequestParam(value = "type", required = false) String type) throws IOException {
        Properties keys = new Properties();
        
        //get message key from property file
        InputStream inputStream = null;
        try {
            if ("cbuilder".equals(name)) {
                if (type != null && (type.endsWith("form") || type.endsWith("datalist") || type.endsWith("process"))) {
                    InputStream inputStream2 = null;
                    try {
                        if (type.endsWith("form")) {
                            inputStream2 = this.getClass().getClassLoader().getResourceAsStream("fbuilder.properties");
                        } else if (type.endsWith("datalist")) {
                            inputStream2 = this.getClass().getClassLoader().getResourceAsStream("dbuilder.properties");
                        } else if (type.endsWith("process")) {
                            inputStream2 = this.getClass().getClassLoader().getResourceAsStream("pbuilder.properties");
                        }
                        
                        keys.load(inputStream2);
                    } finally {
                        if (inputStream2 != null) {
                            inputStream2.close();
                        }
                    }
                } else if (type != null) {
                    CustomBuilder builder = CustomBuilderUtil.getBuilder(type);
                    if (builder != null) {
                        ResourceBundle bundle =  pluginManager.getPluginMessageBundle(builder.getClassName(), builder.getResourceBundlePath());
                        if (bundle != null) {
                            map.addAttribute("bundle", bundle);
                        }
                    }
                }
                
                //reuse userview builder message bundle
                inputStream = this.getClass().getClassLoader().getResourceAsStream("ubuilder.properties");
            } else {
                inputStream = this.getClass().getClassLoader().getResourceAsStream(name + ".properties");
            }
            if (inputStream != null) {
                keys.load(inputStream);
                map.addAttribute("name", name);
                map.addAttribute("keys", keys.keys());

                return "console/i18n/lang";
            } else {
                return "error404";
            }
        } finally {
            if (inputStream != null) {
                inputStream.close();
            }
        }
    }

    @RequestMapping("/console/app/(*:appId)/(~:version)/builder/navigator/(*:builder)/(*:id)")
    public String consoleBuilderNavigator(ModelMap map, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "builder") String builder, @RequestParam(value = "id", required = false) String id) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        Collection<FormDefinition> formDefinitionList = null;
        Collection<DatalistDefinition> datalistDefinitionList = null;
        Collection<UserviewDefinition> userviewDefinitionList = null;

        if (appDef != null) {
            formDefinitionList = formDefinitionDao.getFormDefinitionList(null, appDef, "name", false, null, null);
            datalistDefinitionList = datalistDefinitionDao.getDatalistDefinitionList(null, appDef, "name", false, null, null);
            userviewDefinitionList = userviewDefinitionDao.getUserviewDefinitionList(null, appDef, "name", false, null, null);
        }

        map.addAttribute("builder", builder);
        map.addAttribute("id", id);
        map.addAttribute("appDef", appDef);
        map.addAttribute("formDefinitionList", formDefinitionList);
        map.addAttribute("datalistDefinitionList", datalistDefinitionList);
        map.addAttribute("userviewDefinitionList", userviewDefinitionList);

        return "console/apps/builderItems";
    }

    protected Map<String, String> getPluginType() {
        return PluginManager.getPluginType();
    }

    protected Map<String, String> getPluginTypeForDefaultProperty() {
        Map<String, String> pluginTypeMap = new ListOrderedMap();
        pluginTypeMap.put("org.joget.plugin.base.AuditTrailPlugin", ResourceBundleUtil.getMessage("setting.plugin.auditTrail"));
        pluginTypeMap.put("org.joget.workflow.model.DeadlinePlugin", ResourceBundleUtil.getMessage("setting.plugin.deadline"));
        pluginTypeMap.put("org.joget.workflow.model.ParticipantPlugin", ResourceBundleUtil.getMessage("setting.plugin.processParticipant"));
        pluginTypeMap.put("org.joget.plugin.base.ApplicationPlugin", ResourceBundleUtil.getMessage("setting.plugin.processTool"));
        pluginTypeMap.put("org.joget.apps.app.model.ProcessFormModifier", ResourceBundleUtil.getMessage("setting.plugin.processFormModifier"));

        return PagingUtils.sortMapByValue(pluginTypeMap, false);
    }

    protected String[] getSortedLocalList() {
        Locale[] localeList = Locale.getAvailableLocales();
        String[] localeStringList = new String[localeList.length];
        for (int i = 0; i < localeList.length; i++) {
            localeStringList[i] = localeList[i].toString();
        }
        Arrays.sort(localeStringList);

        return localeStringList;
    }

    protected String checkVersionExist(ModelMap map, String appId, String version) {
        ConsoleWebPlugin consoleWebPlugin = (ConsoleWebPlugin)pluginManager.getPlugin(ConsoleWebPlugin.class.getName());

        // verify app license
        String page = consoleWebPlugin.verifyAppVersion(appId, version);
        //LogUtil.debug(getClass().getName(), "App info: " + consoleWebPlugin.getAppInfo(appId, version));
        return page;
    }
    
    protected Collection<String> validateEmploymentDate (String employeeStartDate, String employeeEndDate) {
        Collection<String> errors = new ArrayList<String> ();
        String format = "yyyy-MM-dd";
        
        //validate start date and end date
        if (!DateUtil.validateDateFormat(employeeStartDate, format)) {
            errors.add(ResourceBundleUtil.getMessage("console.directory.employment.error.startDate.invalid"));
        }
        
        if (!DateUtil.validateDateFormat(employeeEndDate, format)) {
            errors.add(ResourceBundleUtil.getMessage("console.directory.employment.error.endDate.invalid"));
        }
        
        if (!DateUtil.compare(employeeStartDate, employeeEndDate, format)) {
            errors.add(ResourceBundleUtil.getMessage("console.directory.employment.error.startdate.endDate.compare"));
        }
        
        return errors;
    }
    @RequestMapping(value="/console/app/(*:appId)/(~:version)/userview/(*:userviewId)/screenshot/submit", method = RequestMethod.POST)
    public void consoleUserviewScreenshotSubmit(HttpServletRequest request, HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "userviewId") String userviewId) throws IOException {

        // validate input
        appId = SecurityUtil.validateStringInput(appId);
        version = SecurityUtil.validateStringInput(version);
        userviewId = SecurityUtil.validateStringInput(userviewId);
        
        // check to ensure that userview is published
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        // get base64 encoded image in POST body
        String imageBase64 = request.getParameter("base64data");
        imageBase64 = imageBase64.substring("data:image/png;base64,".length());
        
        // convert into bytes
        byte[] decodedBytes = Base64.decodeBase64(imageBase64.getBytes());        
        
        // save into image file
        String appVersion = (version != null && !version.isEmpty()) ? appDef.getVersion().toString() : "";
        String filename = SecurityUtil.normalizedFileName(appDef.getId() + "_" + appVersion + "_" + userviewId + ".png");
        String path = SetupManager.getBaseDirectory() + File.separator + "app_screenshots";
        new File(path).mkdirs();
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(decodedBytes));
        File f = new File(path, filename);
        ImageIO.write(image, "png", f);
        
        LogUtil.debug(getClass().getName(), "Created screenshot for userview " + userviewId + " in " + appId);
    }

    @RequestMapping(value="/userview/screenshot/(*:appId)/(*:userviewId)")
    public void consoleUserviewScreenshot(HttpServletRequest request, HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "userviewId") String userviewId) throws IOException {
        // validate input
        appId = SecurityUtil.validateStringInput(appId);
        version = SecurityUtil.validateStringInput(version);
        userviewId = SecurityUtil.validateStringInput(userviewId);

        version = (version != null) ? version : "";
        String filename = SecurityUtil.normalizedFileName(appId + "_" + version + "_" + userviewId + ".png");
        String path = SetupManager.getBaseDirectory() + File.separator + "app_screenshots";
        InputStream imageInput = null;
        OutputStream out = null;
        try {
            File f = new File(path, filename);
            if (!f.exists()) {
                String defaultImage = "images/sampleapp.png";
                imageInput = getClass().getClassLoader().getResourceAsStream(defaultImage);
            } else {
                imageInput = new FileInputStream(f);
            }

            // Check if imageInput is null before proceeding
            if (imageInput == null) {
                LogUtil.error(getClass().getName(), null, "Failed to load image resource");
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
                return;
            }

            response.setContentType("image/png");
            out = response.getOutputStream();

            // Check if out is null before proceeding
            if (out == null) {
                LogUtil.error(getClass().getName(), null, "Failed to get response output stream");
                return;
            }

            byte[] bbuf = new byte[65536];
            DataInputStream in = new DataInputStream(imageInput);
            int length = 0;
            while ((length = in.read(bbuf)) != -1) {
                out.write(bbuf, 0, length);
            }
        } finally {
            if (imageInput != null) {
                try {
                    imageInput.close();
                } catch(Exception e) {  
                    LogUtil.error(getClass().getName(), e, "");
                }
            }
            if (out != null) {
                try {
                    out.close();        
                } catch(Exception e) {                
                    LogUtil.error(getClass().getName(), e, "");
                }
            }
        }
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/navigator")
    public String consoleAppNavigator(ModelMap map, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        Collection<FormDefinition> formDefinitionList = null;
        Collection<DatalistDefinition> datalistDefinitionList = null;
        Collection<UserviewDefinition> userviewDefinitionList = null;

        if (appDef != null) {
            formDefinitionList = formDefinitionDao.getFormDefinitionList(null, appDef, "name", false, null, null);
            datalistDefinitionList = datalistDefinitionDao.getDatalistDefinitionList(null, appDef, "name", false, null, null);
            userviewDefinitionList = userviewDefinitionDao.getUserviewDefinitionList(null, appDef, "name", false, null, null);
        }

        map.addAttribute("appDef", appDef);
        map.addAttribute("tagDef", TaggingUtil.getDefinition(appDef));
        map.addAttribute("formDefinitionList", formDefinitionList);
        map.addAttribute("datalistDefinitionList", datalistDefinitionList);
        map.addAttribute("userviewDefinitionList", userviewDefinitionList);
        
        return "console/apps/navigator";
    }
    
    @RequestMapping("/console/app/(*:appId)/(~:version)/customBuilders")
    public String consoleAppCustomBuildersNav(ModelMap map, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version) {
        AppDefinition appDef = appService.getAppDefinition(appId, version);

        Collection<BuilderDefinition> builderDefinitionList = null;

        if (appDef != null) {
            builderDefinitionList = builderDefinitionDao.getList(appDef, "name", false, null, null);
        }

        map.addAttribute("appDef", appDef);
        map.addAttribute("tagDef", TaggingUtil.getDefinition(appDef));
        map.addAttribute("builderDefinitionList", builderDefinitionList);
        
        Map<String, CustomBuilder> builders = CustomBuilderUtil.getBuilderList();
        map.addAttribute("builders", builders);
        
        return "console/apps/customBuilders";
    }
    
    @RequestMapping({"/desktop","/desktop/home"})
    public String desktopHome() {
        UserviewDefinition defaultUserview = userviewService.getDefaultUserview();
        if (defaultUserview != null && !isBackendLicense()) {
            // redirect to app center userview
            String path = "redirect:/web/userview/" + defaultUserview.getAppId() + "/" + defaultUserview.getId();
            return path;
        } else {
            return "redirect:/web/console/home";
        }
    }

    @RequestMapping("/desktop/apps")
    public String desktopApps(ModelMap model) {
        // Get published apps
        Collection<AppDefinition> publishedList = appDefinitionDao.findPublishedApps("name", Boolean.FALSE, null, null);
        Collection<AppDefinition> filteredPublishedList = new ArrayList<>();

        for (AppDefinition appDef : publishedList) {
            if (AppUtil.isAppEditableByCurrentUser(appDef)) {
               filteredPublishedList.add(appDef);
            }
        }

        // Get app IDs of published apps
        Collection<String> publishedIdSet = new HashSet<>();
        for (AppDefinition appDef : filteredPublishedList) {
            publishedIdSet.add(appDef.getAppId());
        }

        // get list of unpublished apps
        Collection<AppDefinition> unpublishedList = new ArrayList<AppDefinition>();
        Collection<AppDefinition> appDefinitionList = appDefinitionDao.findLatestVersions(null, null, null, "name", Boolean.FALSE, null, null);
        for (Iterator<AppDefinition> i=appDefinitionList.iterator(); i.hasNext();) {
            AppDefinition appDef = i.next();
            if (!publishedIdSet.contains(appDef.getAppId())) {
                if (AppUtil.isAppEditableByCurrentUser(appDef)) {
                    unpublishedList.add(appDef);
                }
            }
        }
        model.addAttribute("appDefinitionList", appDefinitionList);
        model.addAttribute("appPublishedList", filteredPublishedList);
        model.addAttribute("appUnpublishedList", unpublishedList);
        return "desktop/apps";
    }

    @RequestMapping("/desktop/app/import")
    public String desktopAppImport() {
        return "console/apps/import";
    }

    @RequestMapping(value = "/desktop/app/import/submit", method = RequestMethod.POST)
    public String desktopAppImportSubmit(ModelMap map) throws IOException {
        Collection<String> errors = new ArrayList<String>();
        
        MultipartFile appZip = null;
        
        try {
            appZip = FileStore.getFile("appZip");
        } catch (FileLimitException e) {
            errors.add(ResourceBundleUtil.getMessage("general.error.fileSizeTooLarge", new Object[]{FileStore.getFileSizeLimit()}));
        }

        AppDefinition appDef = null;
        if (appZip != null) {
            appDef = appService.importApp(appZip.getBytes());
        }

        if (appDef == null || !errors.isEmpty()) {
            map.addAttribute("error", true);
            map.addAttribute("errorList", errors);
            return "console/apps/import";
        } else {
            String appId = appDef.getAppId();
            String contextPath = WorkflowUtil.getHttpServletRequest().getContextPath();
            String url = contextPath + "/web/console/app/" + appId + "/builders";
            map.addAttribute("url", url);
            map.addAttribute("appId", appId);
            map.addAttribute("appVersion", appDef.getVersion());
            map.addAttribute("isPublished", appDef.isPublished());
            return "console/apps/packageUploadSuccess";
        }
    }
    
    @RequestMapping({"/json/console/app/(*:appId)/(~:version)/userview/(*:userviewId)/json"})
    public void getUserviewJson(Writer writer, HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "userviewId") String userviewId) throws IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        if (appDef == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        UserviewDefinition userview = userviewDefinitionDao.loadById(userviewId, appDef);
        if (userview == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        String userviewJson = userview.getJson();
        writer.write(PropertyUtil.propertiesJsonLoadProcessing(userviewJson));
    }

    @RequestMapping({"/json/console/app/(*:appId)/(~:version)/form/(*:formId)/json"})
    public void getFormJson(Writer writer, HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "formId") String formId) throws IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        if (appDef == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        FormDefinition formDef = formDefinitionDao.loadById(formId, appDef);
        if (formDef == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        String formJson = formDef.getJson();
        writer.write(PropertyUtil.propertiesJsonLoadProcessing(formJson));
    }

    @RequestMapping({"/json/console/app/(*:appId)/(~:version)/datalist/(*:datalistId)/json"})
    public void getDatalistJson(Writer writer, HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version, @RequestParam(value = "datalistId") String datalistId) throws IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        if (appDef == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        DatalistDefinition datalistDef = datalistDefinitionDao.loadById(datalistId, appDef);
        if (datalistDef == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        String datalistJson = datalistDef.getJson();
        writer.write(PropertyUtil.propertiesJsonLoadProcessing(datalistJson));
    }
    
    @RequestMapping("/json/console/locales")
    public void consoleJsonLocaleList(Writer writer) throws JSONException {
        JSONObject jsonObject = new JSONObject();
        // using accumulate because it will flatten the String[] returned by getSortedLocalList
        jsonObject.accumulate("data", getSortedLocalList());

        jsonObject.write(writer);
    }
    
    @RequestMapping("/json/console/app/(*:appId)/(~:version)/adminbar/builder/menu")
    public void consoleJsonAdminbarBuilderMenu(Writer writer, HttpServletRequest request, HttpServletResponse response, @RequestParam(value = "appId") String appId, @RequestParam(value = "version", required = false) String version) throws JSONException, IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        if (appDef == null) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }
        JSONArray jsonArr = new JSONArray();
        JSONArray elementsArr = null;
        Map obj = null;
        
        String systemSettings = setupManager.getSettingValue("systemTheme");
        String baseUrl = request.getContextPath() + "/web/console/app/"+appDef.getAppId()+"/" + appDef.getVersion();
        
        Map data = new HashMap();
        data.put("value", "form");
        data.put("label", ResourceBundleUtil.getMessage("fbuilder.title"));
        data.put("icon", "fas fa-file-alt");
        data.put("color", "#3f84f4");
        data.put("theme", systemSettings);

        Collection<FormDefinition> forms = formDefinitionDao.getFormDefinitionList(
            null,
            appDef,
            "name",
            false,
            null,
            null
        );
        if (forms != null) {
            List<FormDefinition> list = new ArrayList<FormDefinition>();
            list.addAll(forms);
            Collections.sort(list, new Comparator<FormDefinition>() {

                @Override
                public int compare(FormDefinition o1, FormDefinition o2) {
                    return o1.getName().toLowerCase().compareTo(o2.getName().toLowerCase());
                }
            });
            
            elementsArr = new JSONArray();
            for (FormDefinition e : list) {
                obj = new HashMap();
                obj.put("id", e.getId());
                obj.put("url", baseUrl + "/form/builder/" + e.getId());
                obj.put("label", e.getName());
                obj.put("subLabel", e.getTableName());
                elementsArr.put(obj);
            }
            data.put("elements", elementsArr);
        }
        jsonArr.put(data);
        
        data = new HashMap();
        data.put("value", "datalist");
        data.put("label", ResourceBundleUtil.getMessage("dbuilder.title"));
        data.put("icon", "fas fa-table");
        data.put("color", "#6638b6");
        data.put("theme", systemSettings);

        Collection<DatalistDefinition> datalist = datalistDefinitionDao.getDatalistDefinitionList(
            null,
            appDef,
            "name",
            false,
            null,
            null
        );

        if (datalist != null) {
            List<DatalistDefinition> list = new ArrayList<DatalistDefinition>();
            list.addAll(datalist);
            
            Collections.sort(list, new Comparator<DatalistDefinition>() {

                @Override
                public int compare(DatalistDefinition o1, DatalistDefinition o2) {
                    return o1.getName().toLowerCase().compareTo(o2.getName().toLowerCase());
                }
            });
            
            elementsArr = new JSONArray();
            for (DatalistDefinition e : list) {
                obj = new HashMap();
                obj.put("id", e.getId());
                obj.put("url", baseUrl + "/datalist/builder/" + e.getId());
                obj.put("label", e.getName());
                elementsArr.put(obj);
            }
            data.put("elements", elementsArr);
        }
        jsonArr.put(data);
        
        data = new HashMap();
        data.put("value", "userview");
        data.put("label", ResourceBundleUtil.getMessage("ubuilder.title"));
        data.put("icon", "fas fa-desktop");
        data.put("color", "#f3b328");
        // update appPublished after app generation
        data.put("appPublished", Boolean.toString(appDef.isPublished()));
        if (appDef.isPublished()) {
            data.put("published", "<small class=\"published\"> (" + ResourceBundleUtil.getMessage("console.app.common.label.published") + ")</small>");
        }
        data.put("theme", systemSettings);

        Collection<UserviewDefinition> userview = userviewDefinitionDao.getUserviewDefinitionList(
            null,
            appDef,
            "name",
            false,
            null,
            null
        );

        if (userview != null) {
            List<UserviewDefinition> list = new ArrayList<UserviewDefinition>();
            list.addAll(userview);
            
            Collections.sort(list, new Comparator<UserviewDefinition>() {

                @Override
                public int compare(UserviewDefinition o1, UserviewDefinition o2) {
                    return o1.getName().toLowerCase().compareTo(o2.getName().toLowerCase());
                }
            });
            
            elementsArr = new JSONArray();
            for (UserviewDefinition e : list) {
                obj = new HashMap();
                obj.put("id", e.getId());
                obj.put("url", baseUrl + "/userview/builder/" + e.getId());
                obj.put("label", e.getName());
                elementsArr.put(obj);
            }
            data.put("elements", elementsArr);
        }
        jsonArr.put(data);
        
        data = new HashMap();
        data.put("value", "process");
        data.put("label", ResourceBundleUtil.getMessage("pbuilder.title"));
        data.put("icon", "fas fa-project-diagram");
        data.put("color", "#dc4438");
        data.put("theme", systemSettings);
        PackageDefinition packageDefinition = appDef.getPackageDefinition();
        if (packageDefinition != null) {
            Long packageVersion = packageDefinition.getVersion();
            Collection<WorkflowProcess> processList = workflowManager.getProcessList(appId, packageVersion.toString());
            
            List<WorkflowProcess> list = new ArrayList<WorkflowProcess>();
            list.addAll(processList);
            Collections.sort(list, new Comparator<WorkflowProcess>() {

                @Override
                public int compare(WorkflowProcess o1, WorkflowProcess o2) {
                    return o1.getName().toLowerCase().compareTo(o2.getName().toLowerCase());
                }
            });
            
            elementsArr = new JSONArray();
            for (WorkflowProcess p : list) {
                obj = new HashMap();
                obj.put("id", p.getIdWithoutVersion());
                obj.put("url", baseUrl + "/process/builder#" + p.getIdWithoutVersion());
                obj.put("label", p.getName());
                elementsArr.put(obj);
            }
            data.put("elements", elementsArr);
            data.put("theme", systemSettings);
        }
        jsonArr.put(data);
        
        List<BuilderDefinition> list = new ArrayList<BuilderDefinition>();

        Collection<BuilderDefinition> builders = builderDefinitionDao.getBuilderDefinitionList(
            null,
            null,
            appDef,
            "name",
            false,
            null,
            null
        );
        if (builders != null) {
            list.addAll(builders);
        }
        Collections.sort(list, new Comparator<BuilderDefinition>() {

            @Override
            public int compare(BuilderDefinition o1, BuilderDefinition o2) {
                return o1.getName().toLowerCase().compareTo(o2.getName().toLowerCase());
            }
        });
        
        for (CustomBuilder cb : CustomBuilderUtil.getBuilderList().values()) {
            Map cdata = new HashMap();
            cdata.put("value", cb.getObjectName());
            cdata.put("label", cb.getLabel());
            cdata.put("icon", cb.getIcon());
            cdata.put("color", cb.getColor());
            cdata.put("theme", systemSettings);
            if (!list.isEmpty()) {
                elementsArr = new JSONArray();
                for (BuilderDefinition e : list) {
                    if (cb.getObjectName().equals(e.getType())) {
                        obj = new HashMap();
                        obj.put("id", e.getId());
                        obj.put("url", baseUrl + "/cbuilder/"+cb.getObjectName()+"/design/" + e.getId());
                        obj.put("label", e.getName());
                        elementsArr.put(obj);
                    }
                }
                cdata.put("elements", elementsArr);
            }
            jsonArr.put(cdata);
        }

        jsonArr.write(writer);
    }
   
    protected JSONArray sortJSONArray(JSONArray jsonArr, final String fieldName, final boolean desc) {
        try {
            JSONArray sortedJsonArray = new JSONArray();

            List<JSONObject> jsonValues = new ArrayList<JSONObject>();
            for (int i = 0; i < jsonArr.length(); i++) {
                jsonValues.add(jsonArr.getJSONObject(i));
            }
            Collections.sort( jsonValues, new Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    String valA = new String();
                    String valB = new String();

                    try {
                        valA = (String) a.get(fieldName);
                        valB = (String) b.get(fieldName);
                    } catch (JSONException e) {}

                    if (desc) {
                        return -valA.compareTo(valB);
                    } else {
                        return valA.compareTo(valB);
                    }
                }
            });

            for (int i = 0; i < jsonArr.length(); i++) {
                sortedJsonArray.put(jsonValues.get(i));
            }
            return sortedJsonArray;
        } catch (Exception e) {
        }
        return jsonArr;
    }
    
    @RequestMapping(value = "/console/app/(*:appId)/(~:version)/dev/submit", method = RequestMethod.POST)
    public void consoleDevSubmit(Writer writer, String id, @RequestParam String appId, @RequestParam(required = false) String version, @RequestParam(value = "json", required = false) String json) throws JSONException, IOException {
        AppDefinition appDef = appService.getAppDefinition(appId, version);
        
        String oldProperties = "{}";  
        Properties props = AppDevUtil.getAppDevProperties(appDef);
        try {
            JSONObject jsonObject = new JSONObject();
            jsonObject.put("id", appDef.getAppId());
            jsonObject.put("name", appDef.getName());
            jsonObject.put(WorkflowUserManager.ROLE_ADMIN, props.getProperty(WorkflowUserManager.ROLE_ADMIN));
            jsonObject.put(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP, props.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP));
            jsonObject.put("orgId", props.getProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_ORG));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_URI, props.getProperty(AppDevUtil.PROPERTY_GIT_URI));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_USERNAME, props.getProperty(AppDevUtil.PROPERTY_GIT_USERNAME));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_PASSWORD, AppDevUtil.protectGitPassword(props.getProperty(AppDevUtil.PROPERTY_GIT_PASSWORD)));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_CONFIG_EXCLUDE_COMMIT, props.getProperty(AppDevUtil.PROPERTY_GIT_CONFIG_EXCLUDE_COMMIT));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_CONFIG_PULL, props.getProperty(AppDevUtil.PROPERTY_GIT_CONFIG_PULL));
            jsonObject.put(AppDevUtil.PROPERTY_GIT_CONFIG_AUTO_SYNC, props.getProperty(AppDevUtil.PROPERTY_GIT_CONFIG_AUTO_SYNC));
            jsonObject.put(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, props.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR, "true"));
            jsonObject.put(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, props.getProperty(AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER, "true"));
            jsonObject.put(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS, props.getProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS, "true"));
            oldProperties = jsonObject.toString(4);
        } catch (Exception e) {
            LogUtil.error(ConsoleWebController.class.getName(), e, "");
        }
        
        try {
            //retrieve from request body if the json is send in file
            json = AppUtil.getSubmittedJsonDefinition(json);

            json = PropertyUtil.propertiesJsonStoreProcessing(oldProperties, json);
            Properties appProps = new Properties();
            JSONObject jsonObject = new JSONObject(json);

            // settings the caller may not change are left out, so they keep their stored value;
            // ordinary saves send them back unchanged, so they are ignored rather than refused
            boolean isRealAdmin = AppDevUtil.isCurrentUserNativeAdmin();
            boolean isAppCreator = !isRealAdmin && AppDevUtil.isCurrentUserAppCreatorOf(appDef);

            // the delegated App Designer users and groups decide who may design the app, so like the
            // settings page, only a real Admin or the App Creator may change them
            if (isRealAdmin || isAppCreator) {
                if (!jsonObject.isNull(WorkflowUserManager.ROLE_ADMIN)) {
                    appProps.setProperty(WorkflowUserManager.ROLE_ADMIN, jsonObject.getString(WorkflowUserManager.ROLE_ADMIN));
                }
                if (!jsonObject.isNull(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP)) {
                    appProps.setProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP, jsonObject.getString(EnhancedWorkflowUserManager.ROLE_ADMIN_GROUP));
                }
                if (!jsonObject.isNull("orgId")) {
                    appProps.setProperty(EnhancedWorkflowUserManager.ROLE_ADMIN_ORG, jsonObject.getString("orgId"));
                }
            }
            // the export permissions restrict the App Creator and delegated App Designers, so only a
            // real Admin may change them, apart from the delegated designer one, which the App Creator
            // may change when the stored settings allow it
            boolean appCreatorMayManage = isAppCreator
                    && "true".equals(props.getProperty(AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS, "true"));
            if (isRealAdmin) {
                copyJsonProperty(jsonObject, appProps, AppDevUtil.PROPERTY_EXPORT_FORM_DATA_APP_CREATOR);
                copyJsonProperty(jsonObject, appProps, AppDevUtil.PROPERTY_ALLOW_APP_CREATOR_MANAGE_EXPORT_PERMISSIONS);
            }
            if (isRealAdmin || appCreatorMayManage) {
                copyJsonProperty(jsonObject, appProps, AppDevUtil.PROPERTY_EXPORT_FORM_DATA_DELEGATED_DESIGNER);
            }
            if (!jsonObject.isNull(AppDevUtil.PROPERTY_GIT_URI)) {
                appProps.setProperty(AppDevUtil.PROPERTY_GIT_URI, jsonObject.getString(AppDevUtil.PROPERTY_GIT_URI));
                appProps.setProperty(AppDevUtil.PROPERTY_GIT_USERNAME, jsonObject.getString(AppDevUtil.PROPERTY_GIT_USERNAME));
                appProps.setProperty(AppDevUtil.PROPERTY_GIT_PASSWORD, AppDevUtil.unprotectGitPassword(jsonObject.getString(AppDevUtil.PROPERTY_GIT_PASSWORD)));
                appProps.setProperty(AppDevUtil.PROPERTY_GIT_CONFIG_EXCLUDE_COMMIT, jsonObject.get(AppDevUtil.PROPERTY_GIT_CONFIG_EXCLUDE_COMMIT).toString());
                appProps.setProperty(AppDevUtil.PROPERTY_GIT_CONFIG_PULL, jsonObject.get(AppDevUtil.PROPERTY_GIT_CONFIG_PULL).toString());
                appProps.setProperty(AppDevUtil.PROPERTY_GIT_CONFIG_AUTO_SYNC, jsonObject.get(AppDevUtil.PROPERTY_GIT_CONFIG_AUTO_SYNC).toString());
            }
            AppDevUtil.setAppDevProperties(appDef, appProps);
            
            appDef.setName(jsonObject.getString("name"));
            appDefinitionDao.merge(appDef);

            JSONObject result = new JSONObject();
            result.accumulate("success", true);
            result.write(writer);
        } catch (Exception e) {
            JSONObject result = new JSONObject();
            result.accumulate("error", e.getLocalizedMessage());
            result.write(writer);
        }
    }

    private static void copyJsonProperty(JSONObject jsonObject, Properties props, String key) throws JSONException {
        if (!jsonObject.isNull(key)) {
            props.setProperty(key, jsonObject.get(key).toString());
        }
    }

    @RequestMapping(value = "/console/profile/subscription", method = RequestMethod.POST)
    public void profileSubscription(ModelMap model, HttpServletRequest request, HttpServletResponse response, @RequestParam(value = "subscription") String subscription, @RequestParam(value = "deviceId") String deviceId, @RequestParam(value = "appId") String appId, @RequestParam(value = "userviewId") String userviewId) throws IOException {
        // get current user
        User currentUser = userDao.getUser(workflowUserManager.getCurrentUsername());
        if (currentUser == null || workflowUserManager.isCurrentUserAnonymous()) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            return;
        }
        
        deviceId = SecurityUtil.validateStringInput(deviceId);
        userviewId = SecurityUtil.validateStringInput(userviewId);
        appId = SecurityUtil.validateStringInput(appId);

        // save subscription json to user metadata
        Boolean result = PushServiceUtil.storeUserPushSubscription(currentUser.getUsername(), deviceId, appId, userviewId, subscription);
        if (result) {
            response.setStatus(HttpServletResponse.SC_OK);
        } else {
            response.setStatus(HttpServletResponse.SC_NOT_MODIFIED);
        }
    }

    @RequestMapping(value = "/json/push/message", method = RequestMethod.POST)
    public void sendPushMessage(ModelMap model, HttpServletRequest request, HttpServletResponse response, @RequestParam(value = "username") String username, @RequestParam(value = "title", required = false) String title, @RequestParam(value = "text", required = false) String text, @RequestParam(value = "url", required = false) String url, @RequestParam(value = "icon", required = false) String icon, @RequestParam(value = "badge", required = false) String badge) throws IOException, JSONException {
        // get  user
        User user = userDao.getUser(username);
        if (user == null || workflowUserManager.isCurrentUserAnonymous()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND);
            return;
        }

        // send test message
        String message;
        int result = PushServiceUtil.sendUserPushNotification(username, title, text, url, icon, badge, false);
        message = ResourceBundleUtil.getMessage("push.messagesSent") + ": " + result;
        JSONObject jsonObject = new JSONObject();
        jsonObject.put("message", message);
        jsonObject.put("status", result > 0);
        jsonObject.write(response.getWriter());
    }

    @RequestMapping({"/console/app/(*:appId)/(~:version)/logs", "/console/monitor/slogs"})
    public String appLogs(ModelMap map, @RequestParam(required = false) String appId, @RequestParam(required = false) String version) {
        boolean supportMultipleNode = false;
        
        Map<String, String> nodes = new ListOrderedMap();
        String[] tempNodes = ServerUtil.getActiveServerList();
        for (String node : tempNodes) {
            if (node.equals(ServerUtil.getServerName())) {
                nodes.put(node, node + ResourceBundleUtil.getMessage("console.monitor.current"));
            } else {
                nodes.put(node, node);
            }
        }
        Map nodeList = PagingUtils.sortMapByValue(nodes, false);
        map.addAttribute("nodes", nodeList);
        map.addAttribute("currentNode", ServerUtil.getServerName());

        if (tempNodes.length > 1) {
            supportMultipleNode = true;
        }
        map.addAttribute("supportMultipleNode", supportMultipleNode);
        
        if (appId != null) {
            String result = checkVersionExist(map, appId, version);
            boolean protectedReadonly = false;
            if (result != null) {
                protectedReadonly = result.contains("status=invalidLicensor");
                if (!protectedReadonly) {
                    return result;
                }
            }

            AppDefinition appDef = appService.getAppDefinition(appId, version);
            checkAppPublishedVersion(appDef);
            map.addAttribute("appId", appDef.getId());
            map.addAttribute("appVersion", appDef.getVersion());
            map.addAttribute("appDefinition", appDef);
            map.addAttribute("protectedReadonly", protectedReadonly);

            return "console/apps/logViewer";
        } else {
            map.addAttribute("appId", LogViewerAppender.CONSOLE_LOG);
            return "console/monitor/systemLog";
        }
    }

     /**
    * Validates an email address and returns the result as a JSON response.
    * This method handles POST requests to the "/api/validateEmail" endpoint. 
    * It utilizes the StringUtil.validateEmail method to validate the provided email address. 
    */
    @RequestMapping(value = "/api/validateEmail", method = RequestMethod.POST)
    public void validateEmail(HttpServletRequest request, HttpServletResponse response, @RequestParam("email") String email, @RequestParam(value = "multiple", required = false) boolean multiple) {
        try {
            boolean isValid = StringUtil.validateEmail(email, multiple);
            response.setContentType("application/json");
            response.setCharacterEncoding("UTF-8");
            response.getWriter().write("{\"isValid\": " + isValid + "}");
        } catch (IOException e) {
            LogUtil.error(getClass().getName(), e, "Error occurred while validating email.");
        }
    }
}
