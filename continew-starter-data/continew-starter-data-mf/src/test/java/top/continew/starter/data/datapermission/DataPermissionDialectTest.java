/*
 * Copyright (c) 2022-present Charles7c Authors. All Rights Reserved.
 * <p>
 * Licensed under the GNU LESSER GENERAL PUBLIC LICENSE 3.0;
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.gnu.org/licenses/lgpl.html
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package top.continew.starter.data.datapermission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.query.CPI;
import com.mybatisflex.core.query.QueryColumn;
import com.mybatisflex.core.query.QueryWrapper;
import org.aspectj.lang.ProceedingJoinPoint;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * {@link DataPermissionDialect} 与 {@link DataPermissionAspect} 离线单元测试
 *
 * @author Charles7c
 * @since 3.1.0
 */
class DataPermissionDialectTest {

    @AfterEach
    void cleanupStack() {
        while (DataPermissionAspect.currentDataPermission() != null) {
            DataPermissionAspect.pop();
        }
    }

    @Test
    void shouldCombineMultiRoleScopesWithOrAndIsolateExistingWhereOr() throws Exception {
        DataPermissionCurrentUser user = user("1", "10",
            role("R1", DataScope.DEPT),
            role("R2", DataScope.SELF));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        DataPermissionAspect.push(annotationOf("defaultPerm"));

        QueryWrapper queryWrapper = QueryWrapper.create()
            .select("*")
            .from("sys_user")
            .where(new QueryColumn("status").eq(1).or(new QueryColumn("status").eq(2)));

        String sql = dialect.forSelectByQuery(queryWrapper);
        Object[] args = CPI.getValueArray(queryWrapper);

        assertThat(sql).contains(
            "(`sys_user`.`status` = ? OR `sys_user`.`status` = ?) AND (`sys_user`.`dept_id` = ? OR `sys_user`.`create_user` = ?)");
        assertThat(args).containsExactly(1, 2, "10", "1");
    }

    @Test
    void shouldSkipRewritingWhenAllScopePresentInAnyPosition() throws Exception {
        DataPermissionAspect.push(annotationOf("defaultPerm"));
        Set<DataPermissionCurrentUser.CurrentUserRole> roles = new LinkedHashSet<>();
        roles.add(role("R1", DataScope.DEPT));
        roles.add(role("R2", DataScope.ALL));
        roles.add(role("R3", DataScope.CUSTOM));
        DataPermissionCurrentUser user = userOf("1", "10", roles);

        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        String sql = dialect.forSelectByQuery(queryWrapper);

        assertThat(sql).doesNotContain("dept_id").doesNotContain("WHERE");
        assertThat(CPI.getValueArray(queryWrapper)).isEmpty();

        Set<DataPermissionCurrentUser.CurrentUserRole> allFirstRoles = new LinkedHashSet<>();
        allFirstRoles.add(role("R1", DataScope.ALL));
        allFirstRoles.add(role("R2", DataScope.SELF));
        QueryWrapper allFirstQuery = QueryWrapper.create().select("*").from("sys_user");
        String allFirstSql = new DataPermissionDialect(
            filterOf(true, userOf("1", "10", allFirstRoles))).forSelectByQuery(allFirstQuery);
        assertThat(allFirstSql).doesNotContain("create_user");
    }

    @Test
    void shouldBeIdempotentWhenSameQueryWrapperExecutedTwice() throws Exception {
        DataPermissionCurrentUser user = user("1", "10", role("R1", DataScope.DEPT));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        DataPermissionAspect.push(annotationOf("defaultPerm"));

        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        String firstSql = dialect.forSelectByQuery(queryWrapper);
        String secondSql = dialect.forSelectByQuery(queryWrapper);

        assertThat(secondSql).isEqualTo(firstSql);
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly("10");
    }

    @Test
    void shouldNotRewriteWhenFilterDisabledOrAnnotationAbsent() throws Exception {
        DataPermissionCurrentUser user = user("1", "10", role("R1", DataScope.DEPT));
        DataPermissionAspect.push(annotationOf("defaultPerm"));

        QueryWrapper disabledQuery = QueryWrapper.create().select("*").from("sys_user");
        String disabledSql = new DataPermissionDialect(filterOf(false, user))
            .forSelectByQuery(disabledQuery);
        assertThat(disabledSql).doesNotContain("WHERE");
        assertThat(CPI.getValueArray(disabledQuery)).isEmpty();

        DataPermissionAspect.pop();
        QueryWrapper noAnnotationQuery = QueryWrapper.create().select("*").from("sys_user");
        String noAnnotationSql = new DataPermissionDialect(filterOf(true, user))
            .forSelectByQuery(noAnnotationQuery);
        assertThat(noAnnotationSql).doesNotContain("WHERE");
        assertThat(CPI.getValueArray(noAnnotationQuery)).isEmpty();
    }

    @Test
    void shouldDeduplicateNonCustomScopesAndKeepEachCustomRoleCondition() throws Exception {
        DataPermissionCurrentUser user = user("1", "10",
            role("R1", DataScope.CUSTOM),
            role(null, DataScope.SELF),
            role("R2", DataScope.SELF),
            role("R3", DataScope.CUSTOM));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        DataPermissionAspect.push(annotationOf("defaultPerm"));

        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        String sql = dialect.forSelectByQuery(queryWrapper);

        assertThat(sql).containsOnlyOnce("create_user");
        assertThat(sql.split("FROM `sys_role_dept`", -1)).hasSize(3);
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly("R1", "1", "R3");
    }

    @Test
    void shouldUseAnnotatedTableAliasAndColumnNames() throws Exception {
        DataPermissionCurrentUser user = user("1", "10", role("R1", DataScope.DEPT));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        DataPermissionAspect.push(annotationOf("aliasedPerm"));

        QueryWrapper queryWrapper = QueryWrapper.create()
            .select("*")
            .from("sys_user")
            .as("u");
        String sql = dialect.forSelectByQuery(queryWrapper);

        assertThat(sql).contains("`u`.`org_id` = ?");
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly("10");
    }

    @Test
    void shouldParameterizeCustomConditionAndRoleId() throws Exception {
        String maliciousRoleId = "R1' OR '1'='1";
        DataPermissionCurrentUser user = user("1", "10",
            role(maliciousRoleId, DataScope.CUSTOM));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        DataPermissionAspect.push(annotationOf("defaultPerm"));

        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        String sql = dialect.forSelectByQuery(queryWrapper);

        assertThat(sql).contains("IN (SELECT")
            .doesNotContain(maliciousRoleId)
            .doesNotContain("OR '1'='1");
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly(maliciousRoleId);
    }

    @Test
    void shouldParameterizeSelfConditionAndUserId() throws Exception {
        String maliciousUserId = "1' OR '1'='1";
        DataPermissionCurrentUser user = user(maliciousUserId, "10",
            role("R1", DataScope.SELF));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        DataPermissionAspect.push(annotationOf("defaultPerm"));

        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        String sql = dialect.forSelectByQuery(queryWrapper);

        assertThat(sql).contains("`sys_user`.`create_user` = ?")
            .doesNotContain(maliciousUserId);
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly(maliciousUserId);
    }

    @Test
    void shouldParameterizeDeptConditionAndDeptId() throws Exception {
        String maliciousDeptId = "10) OR 1=1 --";
        DataPermissionCurrentUser user = user("1", maliciousDeptId,
            role("R1", DataScope.DEPT));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        DataPermissionAspect.push(annotationOf("defaultPerm"));

        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        String sql = dialect.forSelectByQuery(queryWrapper);

        assertThat(sql).contains("`sys_user`.`dept_id` = ?")
            .doesNotContain(maliciousDeptId)
            .doesNotContain("OR 1=1");
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly(maliciousDeptId);
    }

    @Test
    void shouldParameterizeDeptAndChildAndSupportPostgreSql() throws Exception {
        String maliciousDeptId = "10) OR 1=1 --";
        DataPermissionCurrentUser user = user("1", maliciousDeptId,
            role("R1", DataScope.DEPT_AND_CHILD));
        DataPermissionAspect.push(annotationOf("defaultPerm"));

        DataPermissionDialect mysqlDialect = new DataPermissionDialect(filterOf(true, user),
            DbType.MYSQL);
        QueryWrapper mysqlQuery = QueryWrapper.create().select("*").from("sys_user");
        String mysqlSql = mysqlDialect.forSelectByQuery(mysqlQuery);
        assertThat(mysqlSql).contains("find_in_set(?, ancestors)")
            .doesNotContain(maliciousDeptId)
            .doesNotContain("OR 1=1");
        assertThat(CPI.getValueArray(mysqlQuery))
            .containsExactly(maliciousDeptId, maliciousDeptId);

        DataPermissionDialect pgDialect = new DataPermissionDialect(filterOf(true, user),
            DbType.POSTGRE_SQL);
        QueryWrapper pgQuery = QueryWrapper.create().select("*").from("sys_user");
        String pgSql = pgDialect.forSelectByQuery(pgQuery);
        assertThat(pgSql).contains("\"dept_id\"")
            .contains("position(concat(',', ?, ',') in concat(',', ancestors, ',')) > 0")
            .doesNotContain(maliciousDeptId)
            .doesNotContain("`");
        assertThat(CPI.getValueArray(pgQuery))
            .containsExactly(maliciousDeptId, maliciousDeptId);
    }

    @Test
    void shouldRejectUnsupportedDbTypeAtConstruction() {
        assertThatThrownBy(() -> new DataPermissionDialect(filterOf(false, null),
            DbType.ORACLE)).isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("ORACLE");
    }

    @Test
    void shouldFailClosedWhenIdentityContextIsMissing() throws Exception {
        DataPermissionAspect.push(annotationOf("defaultPerm"));
        assertFailsClosed(null, IllegalStateException.class);
        assertFailsClosed(userOf("1", "10", null), IllegalStateException.class);
        assertFailsClosed(userOf("1", "10", Collections.emptySet()),
            IllegalStateException.class);

        Set<DataPermissionCurrentUser.CurrentUserRole> nullRoleSet = new LinkedHashSet<>();
        nullRoleSet.add(null);
        assertFailsClosed(userOf("1", "10", nullRoleSet), IllegalStateException.class);

        Set<DataPermissionCurrentUser.CurrentUserRole> nullScopeSet = new LinkedHashSet<>();
        nullScopeSet.add(role("R1", null));
        assertFailsClosed(userOf("1", "10", nullScopeSet), IllegalArgumentException.class);
    }

    @Test
    void shouldFailClosedWhenScopeIdentityFieldsAreBlank() throws Exception {
        DataPermissionAspect.push(annotationOf("defaultPerm"));
        assertFailsClosed(user("1", "", role("R1", DataScope.DEPT)),
            IllegalStateException.class);
        assertFailsClosed(user("1", " ", role("R1", DataScope.DEPT_AND_CHILD)),
            IllegalStateException.class);
        assertFailsClosed(user(" ", "10", role("R1", DataScope.SELF)),
            IllegalStateException.class);
        assertFailsClosed(user("1", "10", role(null, DataScope.CUSTOM)),
            IllegalStateException.class);
        assertFailsClosed(user("1", "10", role(" ", DataScope.CUSTOM)),
            IllegalStateException.class);
    }

    @Test
    void shouldNotMutateQueryWrapperWhenAnyRoleFailsValidation() throws Exception {
        DataPermissionAspect.push(annotationOf("defaultPerm"));
        DataPermissionCurrentUser user = user("1", "10",
            role("R1", DataScope.DEPT),
            role("R2", null));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");

        assertThatThrownBy(() -> dialect.forSelectByQuery(queryWrapper))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(CPI.getWhereQueryCondition(queryWrapper)).isNull();
        assertThat(CPI.getValueArray(queryWrapper)).isEmpty();
    }

    @Test
    void shouldMaintainNestedPermissionStackAcrossAroundAdvice() throws Throwable {
        DataPermission outer = annotationOf("defaultPerm");
        DataPermission inner = annotationOf("aliasedPerm");
        DataPermissionAspect aspect = new DataPermissionAspect();

        ProceedingJoinPoint innerJoinPoint = mock(ProceedingJoinPoint.class);
        when(innerJoinPoint.proceed()).thenAnswer(invocation -> {
            assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(inner);
            return "inner-result";
        });
        ProceedingJoinPoint outerJoinPoint = mock(ProceedingJoinPoint.class);
        when(outerJoinPoint.proceed()).thenAnswer(invocation -> {
            assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(outer);
            Object result = aspect.aroundMethod(innerJoinPoint, inner);
            assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(outer);
            return result;
        });

        assertThat(aspect.aroundMethod(outerJoinPoint, outer)).isEqualTo("inner-result");
        assertThat(DataPermissionAspect.currentDataPermission()).isNull();
    }

    @Test
    void shouldCleanupPermissionStackWhenAroundAdviceThrows() throws Throwable {
        DataPermission permission = annotationOf("defaultPerm");
        DataPermissionAspect aspect = new DataPermissionAspect();
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        when(joinPoint.proceed()).thenThrow(new IllegalStateException("boom"));

        assertThatThrownBy(() -> aspect.aroundMethod(joinPoint, permission))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("boom");
        assertThat(DataPermissionAspect.currentDataPermission()).isNull();
        assertThatThrownBy(() -> aspect.aroundMethod(joinPoint, permission))
            .isInstanceOf(IllegalStateException.class);
        assertThat(DataPermissionAspect.currentDataPermission()).isNull();
    }

    private static void assertFailsClosed(DataPermissionCurrentUser user,
        Class<? extends RuntimeException> exceptionType) {
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        assertThatThrownBy(() -> dialect.forSelectByQuery(queryWrapper))
            .isInstanceOf(exceptionType);
        assertThat(CPI.getWhereQueryCondition(queryWrapper)).isNull();
        assertThat(CPI.getValueArray(queryWrapper)).isEmpty();
    }

    private static DataPermission annotationOf(String methodName) throws NoSuchMethodException {
        Method method = AnnotatedMethods.class.getDeclaredMethod(methodName);
        return method.getAnnotation(DataPermission.class);
    }

    private static DataPermissionFilter filterOf(boolean enabled, DataPermissionCurrentUser user) {
        return new DataPermissionFilter() {

            @Override
            public boolean isFilter() {
                return enabled;
            }

            @Override
            public DataPermissionCurrentUser getCurrentUser() {
                return user;
            }
        };
    }

    private static DataPermissionCurrentUser user(String userId, String deptId,
        DataPermissionCurrentUser.CurrentUserRole... roles) {
        Set<DataPermissionCurrentUser.CurrentUserRole> roleSet = new LinkedHashSet<>();
        for (DataPermissionCurrentUser.CurrentUserRole role : roles) {
            roleSet.add(role);
        }
        return userOf(userId, deptId, roleSet);
    }

    private static DataPermissionCurrentUser userOf(String userId, String deptId,
        Set<DataPermissionCurrentUser.CurrentUserRole> roles) {
        DataPermissionCurrentUser user = new DataPermissionCurrentUser();
        user.setUserId(userId);
        user.setDeptId(deptId);
        user.setRoles(roles);
        return user;
    }

    private static DataPermissionCurrentUser.CurrentUserRole role(String roleId,
        DataScope dataScope) {
        return new DataPermissionCurrentUser.CurrentUserRole(roleId, dataScope);
    }

    /**
     * 注解取样载体：不同方法承载不同 {@link DataPermission} 属性组合
     */
    private static final class AnnotatedMethods {

        @DataPermission
        private void defaultPerm() {
        }

        @DataPermission(tableAlias = "u", deptId = "org_id")
        private void aliasedPerm() {
        }
    }
}
