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
import com.mybatisflex.core.util.MapperUtil;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.annotation.Annotation;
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
    void assertNoLeakedPermissionContext() {
        assertThat(DataPermissionAspect.currentDataPermission()).isNull();
    }

    @Test
    void shouldCombineMultiRoleScopesWithOrAndIsolateExistingWhereOr() throws Throwable {
        DataPermissionCurrentUser user = user("1", "10",
            role("R1", DataScope.DEPT),
            role("R2", DataScope.SELF));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));

        QueryWrapper queryWrapper = QueryWrapper.create()
            .select("*")
            .from("sys_user")
            .where(new QueryColumn("status").eq(1).or(new QueryColumn("status").eq(2)));

        String sql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(queryWrapper));
        Object[] args = CPI.getValueArray(queryWrapper);

        assertThat(sql).contains(
            "(`sys_user`.`status` = ? OR `sys_user`.`status` = ?) AND (`sys_user`.`dept_id` = ? OR `sys_user`.`create_user` = ?)");
        assertThat(args).containsExactly(1, 2, "10", "1");
    }

    @Test
    void shouldSkipRewritingWhenAllScopePresentInAnyPosition() throws Throwable {
        Set<DataPermissionCurrentUser.CurrentUserRole> roles = new LinkedHashSet<>();
        roles.add(role("R1", DataScope.DEPT));
        roles.add(role("R2", DataScope.ALL));
        roles.add(role("R3", DataScope.CUSTOM));
        DataPermissionCurrentUser user = userOf("1", "10", roles);

        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        String sql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(queryWrapper));

        assertThat(sql).doesNotContain("dept_id").doesNotContain("WHERE");
        assertThat(CPI.getValueArray(queryWrapper)).isEmpty();

        Set<DataPermissionCurrentUser.CurrentUserRole> allFirstRoles = new LinkedHashSet<>();
        allFirstRoles.add(role("R1", DataScope.ALL));
        allFirstRoles.add(role("R2", DataScope.SELF));
        QueryWrapper allFirstQuery = QueryWrapper.create().select("*").from("sys_user");
        String allFirstSql = withPermission("defaultPerm", () -> new DataPermissionDialect(
            filterOf(true, userOf("1", "10", allFirstRoles))).forSelectByQuery(allFirstQuery));
        assertThat(allFirstSql).doesNotContain("create_user");
    }

    @Test
    void shouldBeIdempotentWhenSameQueryWrapperExecutedTwice() throws Throwable {
        DataPermissionCurrentUser user = user("1", "10", role("R1", DataScope.DEPT));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");

        String firstSql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(queryWrapper));
        String secondSql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(queryWrapper));

        assertThat(secondSql).isEqualTo(firstSql);
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly("10");
    }

    @Test
    void shouldNotRewriteWhenFilterDisabledOrAnnotationAbsent() throws Throwable {
        DataPermissionCurrentUser user = user("1", "10", role("R1", DataScope.DEPT));

        QueryWrapper disabledQuery = QueryWrapper.create().select("*").from("sys_user");
        String disabledSql = withPermission("defaultPerm", () -> new DataPermissionDialect(
            filterOf(false, user)).forSelectByQuery(disabledQuery));
        assertThat(disabledSql).doesNotContain("WHERE");
        assertThat(CPI.getValueArray(disabledQuery)).isEmpty();

        QueryWrapper noAnnotationQuery = QueryWrapper.create().select("*").from("sys_user");
        String noAnnotationSql = new DataPermissionDialect(filterOf(true, user))
            .forSelectByQuery(noAnnotationQuery);
        assertThat(noAnnotationSql).doesNotContain("WHERE");
        assertThat(CPI.getValueArray(noAnnotationQuery)).isEmpty();
    }

    @Test
    void shouldDeduplicateNonCustomScopesAndKeepEachCustomRoleCondition() throws Throwable {
        DataPermissionCurrentUser user = user("1", "10",
            role("R1", DataScope.CUSTOM),
            role(null, DataScope.SELF),
            role("R2", DataScope.SELF),
            role("R3", DataScope.CUSTOM));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");

        String sql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(queryWrapper));

        assertThat(sql).containsOnlyOnce("create_user");
        assertThat(sql.split("FROM `sys_role_dept`", -1)).hasSize(3);
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly("R1", "1", "R3");
    }

    @Test
    void shouldUseAnnotatedTableAliasAndColumnNames() throws Throwable {
        DataPermissionCurrentUser user = user("1", "10", role("R1", DataScope.DEPT));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper queryWrapper = QueryWrapper.create()
            .select("*")
            .from("sys_user")
            .as("u");

        String sql = withPermission("aliasedPerm",
            () -> dialect.forSelectByQuery(queryWrapper));

        assertThat(sql).contains("`u`.`org_id` = ?");
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly("10");
    }

    @Test
    void shouldParameterizeCustomConditionAndRoleId() throws Throwable {
        String maliciousRoleId = "R1' OR '1'='1";
        DataPermissionCurrentUser user = user("1", "10",
            role(maliciousRoleId, DataScope.CUSTOM));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");

        String sql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(queryWrapper));

        assertThat(sql).contains("IN (SELECT")
            .doesNotContain(maliciousRoleId)
            .doesNotContain("OR '1'='1");
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly(maliciousRoleId);
    }

    @Test
    void shouldParameterizeSelfConditionAndUserId() throws Throwable {
        String maliciousUserId = "1' OR '1'='1";
        DataPermissionCurrentUser user = user(maliciousUserId, "10",
            role("R1", DataScope.SELF));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");

        String sql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(queryWrapper));

        assertThat(sql).contains("`sys_user`.`create_user` = ?")
            .doesNotContain(maliciousUserId);
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly(maliciousUserId);
    }

    @Test
    void shouldParameterizeDeptConditionAndDeptId() throws Throwable {
        String maliciousDeptId = "10) OR 1=1 --";
        DataPermissionCurrentUser user = user("1", maliciousDeptId,
            role("R1", DataScope.DEPT));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");

        String sql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(queryWrapper));

        assertThat(sql).contains("`sys_user`.`dept_id` = ?")
            .doesNotContain(maliciousDeptId)
            .doesNotContain("OR 1=1");
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly(maliciousDeptId);
    }

    @Test
    void shouldParameterizeDeptAndChildAndSupportPostgreSql() throws Throwable {
        String maliciousDeptId = "10) OR 1=1 --";
        DataPermissionCurrentUser user = user("1", maliciousDeptId,
            role("R1", DataScope.DEPT_AND_CHILD));

        DataPermissionDialect mysqlDialect = new DataPermissionDialect(filterOf(true, user),
            DbType.MYSQL);
        QueryWrapper mysqlQuery = QueryWrapper.create().select("*").from("sys_user");
        String mysqlSql = withPermission("defaultPerm",
            () -> mysqlDialect.forSelectByQuery(mysqlQuery));
        assertThat(mysqlSql).contains("find_in_set(?, ancestors)")
            .doesNotContain(maliciousDeptId)
            .doesNotContain("OR 1=1");
        assertThat(CPI.getValueArray(mysqlQuery))
            .containsExactly(maliciousDeptId, maliciousDeptId);

        DataPermissionDialect pgDialect = new DataPermissionDialect(filterOf(true, user),
            DbType.POSTGRE_SQL);
        QueryWrapper pgQuery = QueryWrapper.create().select("*").from("sys_user");
        String pgSql = withPermission("defaultPerm",
            () -> pgDialect.forSelectByQuery(pgQuery));
        assertThat(pgSql).contains("CAST(\"sys_dept\".\"id\" AS TEXT)")
            .contains("position(concat(',', ?, ',') in concat(',', ancestors, ',')) > 0")
            .doesNotContain(maliciousDeptId)
            .doesNotContain("`");
        assertThat(CPI.getValueArray(pgQuery))
            .containsExactly(maliciousDeptId, maliciousDeptId);
    }

    @Test
    void shouldCastIdentityColumnsForPostgreSqlEqualityConditions() throws Throwable {
        DataPermissionCurrentUser deptUser = user("1", "10", role("R1", DataScope.DEPT));
        DataPermissionDialect pgDialect = new DataPermissionDialect(filterOf(true, deptUser),
            DbType.POSTGRE_SQL);
        QueryWrapper deptQuery = QueryWrapper.create().select("*").from("sys_user").as("u");
        String deptSql = withPermission("aliasedPerm",
            () -> pgDialect.forSelectByQuery(deptQuery));
        assertThat(deptSql).contains("\"u\".\"org_id\"")
            .contains("CAST(\"u\".\"org_id\" AS TEXT)")
            .doesNotContain("`");
        assertThat(CPI.getValueArray(deptQuery)).containsExactly("10");

        DataPermissionCurrentUser selfUser = user("1", "10", role("R1", DataScope.SELF));
        DataPermissionDialect selfDialect = new DataPermissionDialect(filterOf(true, selfUser),
            DbType.POSTGRE_SQL);
        QueryWrapper selfQuery = QueryWrapper.create().select("*").from("sys_user");
        String selfSql = withPermission("defaultPerm",
            () -> selfDialect.forSelectByQuery(selfQuery));
        assertThat(selfSql).contains("CAST(\"sys_user\".\"create_user\" AS TEXT)");
        assertThat(CPI.getValueArray(selfQuery)).containsExactly("1");

        DataPermissionCurrentUser customUser = user("1", "10", role("R1", DataScope.CUSTOM));
        DataPermissionDialect customDialect = new DataPermissionDialect(filterOf(true, customUser),
            DbType.POSTGRE_SQL);
        QueryWrapper customQuery = QueryWrapper.create().select("*").from("sys_user");
        String customSql = withPermission("defaultPerm",
            () -> customDialect.forSelectByQuery(customQuery));
        assertThat(customSql).contains("IN (SELECT")
            .contains("CAST(\"sys_role_dept\".\"role_id\" AS TEXT)")
            .doesNotContain("`");
        assertThat(CPI.getValueArray(customQuery)).containsExactly("R1");
    }

    @Test
    void shouldBeIdempotentForClonedAndOptimizedCountWrappers() throws Throwable {
        DataPermissionCurrentUser user = user("1", "10", role("R1", DataScope.DEPT));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        QueryWrapper original = QueryWrapper.create().select("*").from("sys_user");

        String firstSql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(original));

        QueryWrapper clone = original.clone();
        String cloneSql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(clone));
        assertThat(cloneSql).isEqualTo(firstSql);
        assertThat(CPI.getValueArray(clone)).containsExactly("10");

        QueryWrapper optimizedCount = MapperUtil.optimizeCountQueryWrapper(original);
        String countSql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(optimizedCount));
        assertThat(countSql).containsOnlyOnce("`sys_user`.`dept_id` = ?");
        assertThat(CPI.getValueArray(optimizedCount)).containsExactly("10");

        QueryWrapper rawCountSource = QueryWrapper.create().select("*").from("sys_user");
        QueryWrapper rawCount = MapperUtil.rawCountQueryWrapper(rawCountSource);
        String rawCountSql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(rawCount));
        String rawCountSqlAgain = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(rawCount));
        assertThat(rawCountSqlAgain).isEqualTo(rawCountSql);
        assertThat(rawCountSql).containsOnlyOnce("`t`.`dept_id` = ?");
        assertThat(CPI.getValueArray(rawCount)).containsExactly("10");
        assertThat(CPI.getValueArray(rawCountSource)).isEmpty();
    }

    @Test
    void shouldRewriteIndependentCloneAndCountWrapperOnce() throws Throwable {
        DataPermissionCurrentUser user = user("1", "10", role("R1", DataScope.DEPT));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));

        QueryWrapper fresh = QueryWrapper.create().select("*").from("sys_user");
        QueryWrapper cloneBeforeRewrite = fresh.clone();
        String freshSql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(fresh));
        String cloneSql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(cloneBeforeRewrite));
        assertThat(cloneSql).isEqualTo(freshSql);
        assertThat(CPI.getValueArray(fresh)).containsExactly("10");
        assertThat(CPI.getValueArray(cloneBeforeRewrite)).containsExactly("10");

        QueryWrapper countFresh = QueryWrapper.create().select("*").from("sys_user");
        QueryWrapper countWrapper = MapperUtil.optimizeCountQueryWrapper(countFresh);
        String countSql = withPermission("defaultPerm",
            () -> dialect.forSelectByQuery(countWrapper));
        assertThat(countSql).containsOnlyOnce("`sys_user`.`dept_id` = ?");
        assertThat(CPI.getValueArray(countWrapper)).containsExactly("10");
        assertThat(CPI.getValueArray(countFresh)).isEmpty();
    }

    @Test
    void shouldValidateAllRolesBeforeShortCircuitingAllScope() throws Throwable {
        Set<DataPermissionCurrentUser.CurrentUserRole> roles = new LinkedHashSet<>();
        roles.add(role("R1", DataScope.ALL));
        roles.add(role("R2", null));
        DataPermissionDialect dialect = new DataPermissionDialect(
            filterOf(true, userOf("1", "10", roles)));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        withPermission("defaultPerm", () -> {
            assertThatThrownBy(() -> dialect.forSelectByQuery(queryWrapper))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("暂不支持 [null] 数据权限");
            assertThat(CPI.getWhereQueryCondition(queryWrapper)).isNull();
            assertThat(CPI.getValueArray(queryWrapper)).isEmpty();
            return null;
        });
    }

    @Test
    void shouldRejectUnsupportedDbTypeAtConstruction() {
        DataPermissionFilter filter = filterOf(false, null);
        assertThatThrownBy(() -> new DataPermissionDialect(filter, DbType.ORACLE))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("ORACLE");
        assertThatThrownBy(() -> new DataPermissionDialect(filter, null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Data permission dialect db type must not be null");
        assertThatThrownBy(() -> DataPermissionDialect.checkDbType(null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Data permission dialect db type must not be null");
    }

    @Test
    void shouldFailClosedWhenIdentityContextIsMissing() throws Throwable {
        withPermission("defaultPerm", () -> {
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
            return null;
        });
    }

    @Test
    void shouldFailClosedWhenScopeIdentityFieldsAreBlank() throws Throwable {
        withPermission("defaultPerm", () -> {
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
            return null;
        });
    }

    @Test
    void shouldNotMutateQueryWrapperWhenAnyRoleFailsValidation() throws Throwable {
        DataPermissionCurrentUser user = user("1", "10",
            role("R1", DataScope.DEPT),
            role("R2", null));
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        withPermission("defaultPerm", () -> {
            QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
            assertThatThrownBy(() -> dialect.forSelectByQuery(queryWrapper))
                .isInstanceOf(IllegalArgumentException.class);
            assertThat(CPI.getWhereQueryCondition(queryWrapper)).isNull();
            assertThat(CPI.getValueArray(queryWrapper)).isEmpty();
            return null;
        });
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

    @Test
    @SuppressWarnings("deprecation")
    void shouldKeepDeprecatedCompatibilityMethodsWithoutAdviceAnnotations() throws Throwable {
        for (String methodName : new String[] {"beforeMethod", "afterMethod",
            "afterThrowingMethod"}) {
            Method method = DataPermissionAspect.class.getDeclaredMethod(methodName,
                DataPermission.class);
            assertThat(method.isAnnotationPresent(Deprecated.class)).isTrue();
            for (Annotation annotation : method.getAnnotations()) {
                assertThat(annotation.annotationType().getPackageName())
                    .isNotEqualTo("org.aspectj.lang.annotation")
                    .doesNotStartWith("org.springframework.aop");
            }
        }
        Method aroundMethod = DataPermissionAspect.class.getDeclaredMethod("aroundMethod",
            ProceedingJoinPoint.class, DataPermission.class);
        assertThat(aroundMethod.getAnnotation(Around.class)).isNotNull();

        DataPermission permission = annotationOf("defaultPerm");
        DataPermissionAspect aspect = new DataPermissionAspect();
        aspect.beforeMethod(permission);
        try {
            assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(permission);
        } finally {
            aspect.afterMethod(permission);
        }
        assertThat(DataPermissionAspect.currentDataPermission()).isNull();
        aspect.beforeMethod(permission);
        try {
            assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(permission);
        } finally {
            aspect.afterThrowingMethod(permission);
        }
        assertThat(DataPermissionAspect.currentDataPermission()).isNull();
    }

    @Test
    @SuppressWarnings("deprecation")
    void shouldRestoreOuterPermissionAfterNestedCompatibilityAdvice() throws Throwable {
        DataPermission outer = annotationOf("defaultPerm");
        DataPermission inner = annotationOf("aliasedPerm");
        DataPermissionAspect aspect = new DataPermissionAspect();
        aspect.beforeMethod(outer);
        try {
            aspect.beforeMethod(inner);
            try {
                assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(inner);
            } finally {
                aspect.afterMethod(inner);
            }
            assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(outer);
            aspect.beforeMethod(inner);
            try {
                assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(inner);
            } finally {
                aspect.afterThrowingMethod(inner);
            }
            assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(outer);
        } finally {
            aspect.afterMethod(outer);
        }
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

    @SuppressWarnings("unchecked")
    private static <T> T withPermission(String methodName, PermissionAction<T> action)
        throws Throwable {
        DataPermission permission = annotationOf(methodName);
        DataPermissionAspect aspect = new DataPermissionAspect();
        ProceedingJoinPoint joinPoint = mock(ProceedingJoinPoint.class);
        when(joinPoint.proceed()).thenAnswer(invocation -> action.call());
        return (T) aspect.aroundMethod(joinPoint, permission);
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

    @FunctionalInterface
    private interface PermissionAction<T> {

        T call() throws Throwable;
    }

    /**
     * 注解取样载体：不同方法承载不同 {@link DataPermission} 属性组合
     */
    private static final class AnnotatedMethods {

        @DataPermission
        private void defaultPerm() {
            // 仅承载 @DataPermission 注解元数据
        }

        @DataPermission(tableAlias = "u", deptId = "org_id")
        private void aliasedPerm() {
            // 仅承载 @DataPermission 注解元数据
        }
    }
}
