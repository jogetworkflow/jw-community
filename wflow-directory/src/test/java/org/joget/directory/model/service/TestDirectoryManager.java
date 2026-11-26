package org.joget.directory.model.service;

import org.joget.directory.model.Group;
import org.joget.directory.model.Grade;
import org.joget.directory.model.Department;
import org.joget.directory.model.User;
import org.joget.directory.model.Organization;
import java.util.Collection;
import org.joget.commons.util.LogUtil;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringJUnit4ClassRunner;
import org.springframework.util.Assert;

import org.joget.directory.dao.DepartmentDao;
import org.joget.directory.dao.EmploymentDao;
import org.joget.directory.dao.GradeDao;
import org.joget.directory.dao.GroupDao;
import org.joget.directory.dao.OrganizationDao;
import org.joget.directory.dao.UserDao;
import org.joget.directory.model.Employment;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.test.annotation.Rollback;

@RunWith(SpringJUnit4ClassRunner.class)
@ContextConfiguration(locations = {"classpath:testDirectoryApplicationContext.xml"})
public class TestDirectoryManager {

    public static final String TEST_ORGANIZATION = "TEST_ORGANIZATION";
    public static final String TEST_DEPARTMENT_PARENT = "TEST_DEPARTMENT_PARENT";
    public static final String TEST_DEPARTMENT_CHILD = "TEST_DEPARTMENT_CHILD";
    public static final String TEST_DEPARTMENT_OTHER = "TEST_DEPARTMENT_OTHER";
    public static final String TEST_GROUP = "TEST_GROUP";
    public static final String TEST_GRADE = "TEST_GRADE";
    public static final String TEST_USER = "TEST_USER";
    public static final String TEST_DEPARTMENT_PARENT_HOD = "TEST_DEPARTMENT_PARENT_HOD";
    public static final String TEST_DEPARTMENT_CHILD_HOD = "TEST_DEPARTMENT_CHILD_HOD";
    public static final String TEST_USER_HOD = "TEST_USER_HOD";
    
    @Autowired
    @Qualifier("default")
    private DirectoryManager directoryManager;
    
    @Autowired
    private OrganizationDao organizationDao;
    
    @Autowired
    private DepartmentDao departmentDao;
    
    @Autowired
    private EmploymentDao employmentDao;
    
    @Autowired
    private UserDao userDao;
    
    @Autowired
    private GroupDao groupDao;

    @Autowired
    private GradeDao gradeDao;

    @Before
    public void setUp() {
        clean(); //make sure it is clean before start testing
        
        addOrganization(TEST_ORGANIZATION);
        addDepartment(TEST_DEPARTMENT_PARENT);
        addDepartment(TEST_DEPARTMENT_CHILD);
        addGroup(TEST_GROUP);
        addUser(TEST_USER);
        addUser(TEST_DEPARTMENT_PARENT_HOD);
        addUser(TEST_DEPARTMENT_CHILD_HOD);
        addUser(TEST_USER_HOD);
    }

    @After
    public void tearDown() {
        clean();
    }

    @Test
    @Rollback(true)
    public void testUsersAndGroups() {
                
        // assign user to group
        LogUtil.info(getClass().getName(), "testUsersAndGroups: assign user to group");
        userDao.assignUserToGroup(TEST_USER, TEST_GROUP);
        
        // verify user
        LogUtil.info(getClass().getName(), "testUsersAndGroups: verify user");
        User user = directoryManager.getUserByUsername(TEST_USER);
        Assert.isTrue(TEST_USER.equals(user.getFirstName()), "false");

        // verify group
        LogUtil.info(getClass().getName(), "testUsersAndGroups: verify group");
        Group group = null;
        Collection<Group> groupList = directoryManager.getGroupByUsername(TEST_USER);
        if (!groupList.isEmpty()) {
            group = groupList.iterator().next();
        }
        Assert.isTrue(group != null && TEST_GROUP.equals(group.getId()), "false");

        // unassign user from group
        LogUtil.info(getClass().getName(), "testUsersAndGroups: unassign user from group");
        userDao.unassignUserFromGroup(TEST_USER, TEST_GROUP);
        groupList = directoryManager.getGroupByUsername(TEST_USER);
        Assert.isTrue(groupList == null || groupList.isEmpty(), "false");

        // reassign user to group
        LogUtil.info(getClass().getName(), "testUsersAndGroups: reassign user to group");
        userDao.assignUserToGroup(TEST_USER, TEST_GROUP);
    }
    
    @Test
    @Rollback(true)
    public void testOrganizationChart() {
        
        // assign parent department to organization
        LogUtil.info(getClass().getName(), "testOrganizationChart: assign parent department to organization");
        Department dept = directoryManager.getDepartmentById(TEST_DEPARTMENT_PARENT);
        Organization organization = organizationDao.getOrganization(TEST_ORGANIZATION);
        dept.setOrganization(organization);
        departmentDao.updateDepartment(dept);
        Department loadedDept = directoryManager.getDepartmentById(dept.getId());
        Assert.isTrue(loadedDept.getOrganization().getId().equals(organization.getId()), "false");

        // assign sub-department to parent and organization
        LogUtil.info(getClass().getName(), "testOrganizationChart: assign sub-department to parent and organization");
        Department child = directoryManager.getDepartmentById(TEST_DEPARTMENT_CHILD);
        child.setOrganization(organization);
        child.setParent(loadedDept);
        departmentDao.updateDepartment(child);
        Collection<Department> subDepartments = departmentDao.getDepartmentsByParentId(null, TEST_DEPARTMENT_PARENT, null, null, null, null);
        Assert.isTrue(((Department) subDepartments.iterator().next()).getId().equals(child.getId()), "false");

        // assign dept HOD
        LogUtil.info(getClass().getName(), "testOrganizationChart: assign dept HOD");
        addEmployment(TEST_DEPARTMENT_PARENT_HOD, TEST_DEPARTMENT_PARENT, TEST_ORGANIZATION);
        employmentDao.assignUserAsDepartmentHOD(TEST_DEPARTMENT_PARENT_HOD, TEST_DEPARTMENT_PARENT);
        addEmployment(TEST_DEPARTMENT_CHILD_HOD, TEST_DEPARTMENT_CHILD, TEST_ORGANIZATION);
        employmentDao.assignUserAsDepartmentHOD(TEST_DEPARTMENT_CHILD_HOD, TEST_DEPARTMENT_CHILD);

        // assign user to dept
        LogUtil.info(getClass().getName(), "testOrganizationChart: assign user to dept");
        addEmployment(TEST_USER, TEST_DEPARTMENT_CHILD, TEST_ORGANIZATION);
        Collection<User> userHodList = directoryManager.getUserHod(TEST_USER);
        String usernameHod = null;
        if (userHodList != null && !userHodList.isEmpty()) {
            User userHod = userHodList.iterator().next();
            usernameHod = userHod.getUsername();
        }
        Assert.isTrue(TEST_DEPARTMENT_CHILD_HOD.equals(usernameHod), "false");        
        
        // unassign dept HOD
        LogUtil.info(getClass().getName(), "testOrganizationChart: unassign dept HOD");
        employmentDao.unassignUserAsDepartmentHOD(TEST_DEPARTMENT_CHILD_HOD, TEST_DEPARTMENT_CHILD);
        userHodList = directoryManager.getUserHod(TEST_USER);
        usernameHod = null;
        if (userHodList != null && !userHodList.isEmpty()) {
            User userHod = userHodList.iterator().next();
            usernameHod = userHod.getUsername();
        }
        Assert.isTrue(TEST_DEPARTMENT_PARENT_HOD.equals(usernameHod), "false");        
        
        
        // set user direct report to HOD
        LogUtil.info(getClass().getName(), "testOrganizationChart: set user direct report to HOD");
        addEmployment(TEST_USER_HOD, TEST_DEPARTMENT_CHILD, TEST_ORGANIZATION);
        employmentDao.assignUserReportTo(TEST_USER, TEST_USER_HOD);
        userHodList = directoryManager.getUserHod(TEST_USER);
        User userHod = userHodList.iterator().next();
        Assert.isTrue(TEST_USER_HOD.equals(userHod.getUsername()), "false");        
    }

    @Test
    @Rollback(true)
    public void testDeletion() {
        // delete user
        LogUtil.info(getClass().getName(), "testDeletion: delete user");
        userDao.deleteUser(TEST_DEPARTMENT_CHILD_HOD);
        User testUser = directoryManager.getUserByUsername(TEST_DEPARTMENT_CHILD_HOD);
        Assert.isTrue(testUser == null, "false");
        
        // delete department
        LogUtil.info(getClass().getName(), "testDeletion: delete department");
        departmentDao.deleteDepartment(TEST_DEPARTMENT_CHILD);
        Department testDept = directoryManager.getDepartmentById(TEST_DEPARTMENT_CHILD);
        Assert.isTrue(testDept == null, "false");
        
        // delete organization
        LogUtil.info(getClass().getName(), "testDeletion: delete organization");
        organizationDao.deleteOrganization(TEST_ORGANIZATION);
        Organization testOrg = organizationDao.getOrganization(TEST_ORGANIZATION);
        Assert.isTrue(testOrg == null, "false");
    }

    @Test
    @Rollback(true)
    public void testDeleteOrganizationWithEmployeeInTwoDepartments() {
        // a user in two departments of the organization has two employments in it
        LogUtil.info(getClass().getName(), "testDeleteOrganizationWithEmployeeInTwoDepartments: assign user to two departments");
        assignDepartmentToOrganization(TEST_DEPARTMENT_PARENT, null);
        assignDepartmentToOrganization(TEST_DEPARTMENT_CHILD, null);
        addEmployment(TEST_USER, null, null);
        employmentDao.assignUserToOrganization(TEST_USER, TEST_ORGANIZATION);
        employmentDao.assignUserToDepartment(TEST_USER, TEST_DEPARTMENT_PARENT);
        employmentDao.assignUserToDepartment(TEST_USER, TEST_DEPARTMENT_CHILD);
        Assert.isTrue(findEmployments(TEST_USER).size() == 2, "false");

        // delete organization in a single attempt
        LogUtil.info(getClass().getName(), "testDeleteOrganizationWithEmployeeInTwoDepartments: delete organization");
        Assert.isTrue(organizationDao.deleteOrganization(TEST_ORGANIZATION), "false");
        Assert.isTrue(organizationDao.getOrganization(TEST_ORGANIZATION) == null, "false");

        // one employment is kept, no longer linked to the organization
        Collection<Employment> employments = findEmployments(TEST_USER);
        Assert.isTrue(employments.size() == 1 && employments.iterator().next().getOrganizationId() == null, "false");
    }

    @Test
    @Rollback(true)
    public void testDeleteDepartmentWithSubDepartment() {
        // the sub-department has an employee who is also its HOD
        LogUtil.info(getClass().getName(), "testDeleteDepartmentWithSubDepartment: assign HOD to sub-department");
        assignDepartmentToOrganization(TEST_DEPARTMENT_PARENT, null);
        assignDepartmentToOrganization(TEST_DEPARTMENT_CHILD, TEST_DEPARTMENT_PARENT);
        addEmployment(TEST_DEPARTMENT_CHILD_HOD, null, null);
        employmentDao.assignUserToOrganization(TEST_DEPARTMENT_CHILD_HOD, TEST_ORGANIZATION);
        employmentDao.assignUserToDepartment(TEST_DEPARTMENT_CHILD_HOD, TEST_DEPARTMENT_CHILD);
        employmentDao.assignUserAsDepartmentHOD(TEST_DEPARTMENT_CHILD_HOD, TEST_DEPARTMENT_CHILD);

        // delete the parent department in a single attempt
        LogUtil.info(getClass().getName(), "testDeleteDepartmentWithSubDepartment: delete parent department");
        Assert.isTrue(departmentDao.deleteDepartment(TEST_DEPARTMENT_PARENT), "false");
        Assert.isTrue(directoryManager.getDepartmentById(TEST_DEPARTMENT_PARENT) == null, "false");
        Assert.isTrue(directoryManager.getDepartmentById(TEST_DEPARTMENT_CHILD) == null, "false");

        // the HOD's employment is kept, no longer linked to the sub-department
        Collection<Employment> employments = findEmployments(TEST_DEPARTMENT_CHILD_HOD);
        Assert.isTrue(employments.size() == 1 && employments.iterator().next().getDepartmentId() == null, "false");
    }

    @Test
    @Rollback(true)
    public void testDeleteOrganizationWithReportToInThreeDepartments() {
        // the user and the user it reports to each have three employments in the organization, two of each are deleted
        LogUtil.info(getClass().getName(), "testDeleteOrganizationWithReportToInThreeDepartments: assign users to three departments");
        addDepartment(TEST_DEPARTMENT_OTHER);
        assignDepartmentToOrganization(TEST_DEPARTMENT_PARENT, null);
        assignDepartmentToOrganization(TEST_DEPARTMENT_CHILD, null);
        assignDepartmentToOrganization(TEST_DEPARTMENT_OTHER, null);
        for (String username : new String[]{TEST_USER, TEST_USER_HOD}) {
            addEmployment(username, null, null);
            employmentDao.assignUserToOrganization(username, TEST_ORGANIZATION);
            employmentDao.assignUserToDepartment(username, TEST_DEPARTMENT_PARENT);
            employmentDao.assignUserToDepartment(username, TEST_DEPARTMENT_CHILD);
            employmentDao.assignUserToDepartment(username, TEST_DEPARTMENT_OTHER);
            Assert.isTrue(findEmployments(username).size() == 3, "false");
        }
        employmentDao.assignUserReportTo(TEST_USER, TEST_USER_HOD);

        // delete organization in a single attempt
        LogUtil.info(getClass().getName(), "testDeleteOrganizationWithReportToInThreeDepartments: delete organization");
        Assert.isTrue(organizationDao.deleteOrganization(TEST_ORGANIZATION), "false");
        Assert.isTrue(organizationDao.getOrganization(TEST_ORGANIZATION) == null, "false");

        // each user keeps one employment and the report to is kept between them
        Assert.isTrue(findEmployments(TEST_USER).size() == 1, "false");
        Assert.isTrue(findEmployments(TEST_USER_HOD).size() == 1, "false");
        Collection<User> userHodList = directoryManager.getUserHod(TEST_USER);
        Assert.isTrue(userHodList.size() == 1 && TEST_USER_HOD.equals(userHodList.iterator().next().getUsername()), "false");
    }

    @Test
    @Rollback(true)
    public void testDeleteOrganizationWithEmployee() {
        // assign the user's only employment, which is kept (not deleted) when the organization is deleted
        LogUtil.info(getClass().getName(), "testDeleteOrganizationWithEmployee: assign user to organization");
        addEmployment(TEST_USER, null, null);
        employmentDao.assignUserToOrganization(TEST_USER, TEST_ORGANIZATION);
        Assert.isTrue(employmentDao.getTotalEmployments(null, TEST_ORGANIZATION, null, null) == 1, "false");

        // delete organization in a single attempt
        LogUtil.info(getClass().getName(), "testDeleteOrganizationWithEmployee: delete organization");
        Assert.isTrue(organizationDao.deleteOrganization(TEST_ORGANIZATION), "false");
        Assert.isTrue(organizationDao.getOrganization(TEST_ORGANIZATION) == null, "false");

        // employment is kept but no longer linked to the organization
        Collection<Employment> employments = findEmployments(TEST_USER);
        Assert.isTrue(employments.size() == 1 && employments.iterator().next().getOrganizationId() == null, "false");
    }

    @Test
    @Rollback(true)
    public void testDeleteOrganizationWithGroup() {
        // the organization has a group and an employee
        LogUtil.info(getClass().getName(), "testDeleteOrganizationWithGroup: assign group and user to organization");
        Group group = groupDao.getGroup(TEST_GROUP);
        group.setOrganization(organizationDao.getOrganization(TEST_ORGANIZATION));
        groupDao.updateGroup(group);
        Assert.isTrue(groupDao.getGroup(TEST_GROUP).getOrganization() != null, "false");
        addEmployment(TEST_USER, null, null);
        employmentDao.assignUserToOrganization(TEST_USER, TEST_ORGANIZATION);

        // delete organization in a single attempt
        LogUtil.info(getClass().getName(), "testDeleteOrganizationWithGroup: delete organization");
        Assert.isTrue(organizationDao.deleteOrganization(TEST_ORGANIZATION), "false");
        Assert.isTrue(organizationDao.getOrganization(TEST_ORGANIZATION) == null, "false");

        // the group is kept but no longer linked to the organization
        group = groupDao.getGroup(TEST_GROUP);
        Assert.isTrue(group != null && group.getOrganization() == null, "false");
    }

    @Test
    @Rollback(true)
    public void testDeleteOrganizationWithNestedDepartments() {
        // three levels of departments, the employee is in the lowest one
        LogUtil.info(getClass().getName(), "testDeleteOrganizationWithNestedDepartments: assign user to sub-sub-department");
        addDepartment(TEST_DEPARTMENT_OTHER);
        assignDepartmentToOrganization(TEST_DEPARTMENT_PARENT, null);
        assignDepartmentToOrganization(TEST_DEPARTMENT_CHILD, TEST_DEPARTMENT_PARENT);
        assignDepartmentToOrganization(TEST_DEPARTMENT_OTHER, TEST_DEPARTMENT_CHILD);
        addEmployment(TEST_USER, null, null);
        employmentDao.assignUserToOrganization(TEST_USER, TEST_ORGANIZATION);
        employmentDao.assignUserToDepartment(TEST_USER, TEST_DEPARTMENT_OTHER);

        // delete organization in a single attempt
        LogUtil.info(getClass().getName(), "testDeleteOrganizationWithNestedDepartments: delete organization");
        Assert.isTrue(organizationDao.deleteOrganization(TEST_ORGANIZATION), "false");
        Assert.isTrue(organizationDao.getOrganization(TEST_ORGANIZATION) == null, "false");
        for (String id : new String[]{TEST_DEPARTMENT_PARENT, TEST_DEPARTMENT_CHILD, TEST_DEPARTMENT_OTHER}) {
            Assert.isTrue(directoryManager.getDepartmentById(id) == null, "false");
        }

        // the employment is kept but no longer linked to the organization
        Collection<Employment> employments = findEmployments(TEST_USER);
        Assert.isTrue(employments.size() == 1 && employments.iterator().next().getOrganizationId() == null, "false");
    }

    @Test
    @Rollback(true)
    public void testDeleteDepartmentWithEmployee() {
        // the user's only employment is in the department
        LogUtil.info(getClass().getName(), "testDeleteDepartmentWithEmployee: assign user to department");
        assignDepartmentToOrganization(TEST_DEPARTMENT_PARENT, null);
        addEmployment(TEST_USER, null, null);
        employmentDao.assignUserToOrganization(TEST_USER, TEST_ORGANIZATION);
        employmentDao.assignUserToDepartment(TEST_USER, TEST_DEPARTMENT_PARENT);

        // delete department in a single attempt
        LogUtil.info(getClass().getName(), "testDeleteDepartmentWithEmployee: delete department");
        Assert.isTrue(departmentDao.deleteDepartment(TEST_DEPARTMENT_PARENT), "false");
        Assert.isTrue(directoryManager.getDepartmentById(TEST_DEPARTMENT_PARENT) == null, "false");

        // the employment is kept in the organization, no longer linked to the department
        Collection<Employment> employments = findEmployments(TEST_USER);
        Employment employment = employments.iterator().next();
        Assert.isTrue(employments.size() == 1 && employment.getDepartmentId() == null && TEST_ORGANIZATION.equals(employment.getOrganizationId()), "false");
    }

    @Test
    @Rollback(true)
    public void testDeleteGradeWithEmployee() {
        // the user's only employment has the grade
        LogUtil.info(getClass().getName(), "testDeleteGradeWithEmployee: assign user to grade");
        addGrade(TEST_GRADE);
        addEmployment(TEST_USER, null, null);
        employmentDao.assignUserToOrganization(TEST_USER, TEST_ORGANIZATION);
        employmentDao.assignUserToGrade(TEST_USER, TEST_GRADE);
        Assert.isTrue(TEST_GRADE.equals(findEmployments(TEST_USER).iterator().next().getGradeId()), "false");

        // delete grade in a single attempt
        LogUtil.info(getClass().getName(), "testDeleteGradeWithEmployee: delete grade");
        Assert.isTrue(gradeDao.deleteGrade(TEST_GRADE), "false");
        Assert.isTrue(gradeDao.getGrade(TEST_GRADE) == null, "false");

        // the employment is kept in the organization, no longer linked to the grade
        Collection<Employment> employments = findEmployments(TEST_USER);
        Employment employment = employments.iterator().next();
        Assert.isTrue(employments.size() == 1 && employment.getGradeId() == null && TEST_ORGANIZATION.equals(employment.getOrganizationId()), "false");
    }

    protected void addOrganization(String id) {
        LogUtil.info(getClass().getName(), "addOrganization");
        Organization organization = new Organization();
        organization.setId(id);
        organization.setName(id);
        organization.setDescription(id);
        organizationDao.addOrganization(organization);
    }

    protected void addDepartment(String id) {
        LogUtil.info(getClass().getName(), "addDepartment");
        Department department = new Department();
        department.setId(id);
        department.setName(id);
        department.setDescription(id);
        departmentDao.addDepartment(department);
    }

    protected void addGroup(String id) {
        LogUtil.info(getClass().getName(), "addGroup");
        Group group = new Group();
        group.setId(id);
        group.setName(id);
        group.setDescription(id);
        groupDao.addGroup(group);
    }

    protected void addUser(String username) {
        LogUtil.info(getClass().getName(), "addUser");
        User user = new User();
        user.setId(username);
        user.setUsername(username);
        user.setFirstName(username);
        userDao.addUser(user);
    }

    protected void addEmployment(String username, String departmentId, String organizationId) {
        LogUtil.info(getClass().getName(), "addEmployment");
        Employment employment = new Employment();
        employment.setUserId(username);
        employment.setEmployeeCode(username);
        employment.setDepartmentId(departmentId);
        employmentDao.updateEmployment(employment);
    }

    protected void assignDepartmentToOrganization(String departmentId, String parentId) {
        LogUtil.info(getClass().getName(), "assignDepartmentToOrganization");
        Department department = directoryManager.getDepartmentById(departmentId);
        department.setOrganization(organizationDao.getOrganization(TEST_ORGANIZATION));
        if (parentId != null) {
            department.setParent(directoryManager.getDepartmentById(parentId));
        }
        departmentDao.updateDepartment(department);
    }

    protected Collection<Employment> findEmployments(String username) {
        return employmentDao.findEmployments("where e.userId = ?", new String[]{username}, null, null, null, null);
    }

    protected void deleteOrganization(String id) {
        LogUtil.info(getClass().getName(), "deleteOrganization");
        organizationDao.deleteOrganization(id);
    }

    protected void deleteDepartment(String id) {
        LogUtil.info(getClass().getName(), "deleteDepartment");
        departmentDao.deleteDepartment(id);
    }

    protected void addGrade(String id) {
        LogUtil.info(getClass().getName(), "addGrade");
        Grade grade = new Grade();
        grade.setId(id);
        grade.setName(id);
        grade.setDescription(id);
        grade.setOrganization(organizationDao.getOrganization(TEST_ORGANIZATION));
        gradeDao.addGrade(grade);
    }

    protected void deleteGrade(String id) {
        LogUtil.info(getClass().getName(), "deleteGrade");
        if (gradeDao.getGrade(id) != null) {
            gradeDao.deleteGrade(id);
        }
    }

    protected void deleteGroup(String id) {
        LogUtil.info(getClass().getName(), "deleteGroup");
        groupDao.deleteGroup(id);
    }

    protected void deleteUser(String username) {
        LogUtil.info(getClass().getName(), "deleteUser");
        userDao.deleteUser(username);
    }
    
    protected void clean() {
        deleteUser(TEST_USER);
        deleteUser(TEST_DEPARTMENT_PARENT_HOD);
        deleteUser(TEST_DEPARTMENT_CHILD_HOD);
        deleteUser(TEST_USER_HOD);
        deleteGroup(TEST_GROUP);
        deleteGrade(TEST_GRADE);
        deleteDepartment(TEST_DEPARTMENT_OTHER);
        deleteDepartment(TEST_DEPARTMENT_CHILD);
        deleteDepartment(TEST_DEPARTMENT_PARENT);
        deleteOrganization(TEST_ORGANIZATION);
    }
}
