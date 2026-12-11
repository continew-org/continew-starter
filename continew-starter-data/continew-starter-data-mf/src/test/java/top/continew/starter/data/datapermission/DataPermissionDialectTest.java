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

import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.query.CPI;
import com.mybatisflex.core.query.QueryColumn;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * {@link DataPermissionDialect} 与 {@link DataPermissionAspect} 离线单元测试
 *
 * @author luoqiz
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
        Set<DataPermissionCurrentUser.CurrentUserRole> roles = new LinkedHashSet<>();
        roles.add(role("R1", DataScope.DEPT));
        roles.add(role("R2", DataScope.ALL));
        DataPermissionCurrentUser user = new DataPermissionCurrentUser();
        user.setUserId("1");
        user.setDeptId("10");
        user.setRoles(roles);

        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, user));
        DataPermissionAspect.push(annotationOf("defaultPerm"));

        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        String sql = dialect.forSelectByQuery(queryWrapper);

        assertThat(sql).doesNotContain("dept_id").doesNotContain("WHERE");
        assertThat(CPI.getValueArray(queryWrapper)).isEmpty();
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
            .doesNotContain("OR 1=1");
        assertThat(CPI.getValueArray(mysqlQuery))
            .containsExactly(maliciousDeptId, maliciousDeptId);

        DataPermissionDialect pgDialect = new DataPermissionDialect(filterOf(true, user),
            DbType.POSTGRE_SQL);
        QueryWrapper pgQuery = QueryWrapper.create().select("*").from("sys_user");
        String pgSql = pgDialect.forSelectByQuery(pgQuery);
        assertThat(pgSql).contains("\"dept_id\"")
            .contains("position(concat(',', ?, ',') in concat(',', ancestors, ',')) > 0")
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
    void shouldFailClosedWhenFilterActiveButUserOrRolesMissing() throws Exception {
        DataPermissionDialect dialect = new DataPermissionDialect(filterOf(true, null));
        DataPermissionAspect.push(annotationOf("defaultPerm"));
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");

        assertThatThrownBy(() -> dialect.forSelectByQuery(queryWrapper))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldFailClosedWhenScopeIdentityFieldsAreBlank() throws Exception {
        DataPermissionAspect.push(annotationOf("defaultPerm"));

        DataPermissionDialect missingDeptDialect = new DataPermissionDialect(
            filterOf(true, user("1", "", role("R1", DataScope.DEPT))));
        assertThatThrownBy(() -> missingDeptDialect.forSelectByQuery(
            QueryWrapper.create().select("*").from("sys_user")))
            .isInstanceOf(IllegalStateException.class);

        DataPermissionDialect missingUserDialect = new DataPermissionDialect(
            filterOf(true, user(" ", "10", role("R1", DataScope.SELF))));
        assertThatThrownBy(() -> missingUserDialect.forSelectByQuery(
            QueryWrapper.create().select("*").from("sys_user")))
            .isInstanceOf(IllegalStateException.class);

        DataPermissionDialect missingRoleIdDialect = new DataPermissionDialect(
            filterOf(true, user("1", "10", role(null, DataScope.CUSTOM))));
        assertThatThrownBy(() -> missingRoleIdDialect.forSelectByQuery(
            QueryWrapper.create().select("*").from("sys_user")))
            .isInstanceOf(IllegalStateException.class);

        DataPermissionDialect nullRoleDialect = new DataPermissionDialect(
            filterOf(true, user("1", "10", (DataPermissionCurrentUser.CurrentUserRole) null)));
        assertThatThrownBy(() -> nullRoleDialect.forSelectByQuery(
            QueryWrapper.create().select("*").from("sys_user")))
            .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void shouldPreserveOuterAnnotationAcrossNestedAspectStackCalls() throws Exception {
        DataPermission outer = annotationOf("defaultPerm");
        DataPermission inner = annotationOf("aliasedPerm");

        DataPermissionAspect.push(outer);
        assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(outer);

        DataPermissionAspect.push(inner);
        assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(inner);

        DataPermissionAspect.pop();
        assertThat(DataPermissionAspect.currentDataPermission()).isSameAs(outer);

        DataPermissionAspect.pop();
        assertThat(DataPermissionAspect.currentDataPermission()).isNull();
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
        DataPermissionCurrentUser user = new DataPermissionCurrentUser();
        user.setUserId(userId);
        user.setDeptId(deptId);
        Set<DataPermissionCurrentUser.CurrentUserRole> roleSet = new LinkedHashSet<>();
        for (DataPermissionCurrentUser.CurrentUserRole role : roles) {
            roleSet.add(role);
        }
        user.setRoles(roleSet);
        return user;
    }

    private static DataPermissionCurrentUser.CurrentUserRole role(String roleId,
        DataScope dataScope) {
        return new DataPermissionCurrentUser.CurrentUserRole(roleId, dataScope);
    }

    private static final class AnnotatedMethods {

        @DataPermission
        void defaultPerm() {
        }

        @DataPermission(tableAlias = "u")
        void aliasedPerm() {
        }
    }
}
