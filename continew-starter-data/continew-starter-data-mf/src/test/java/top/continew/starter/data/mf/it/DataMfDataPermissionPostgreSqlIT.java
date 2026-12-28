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

package top.continew.starter.data.mf.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.mybatisflex.core.FlexGlobalConfig;
import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.dialect.DialectFactory;
import com.mybatisflex.core.paginate.Page;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import top.continew.starter.data.datapermission.DataPermissionCurrentUser;
import top.continew.starter.data.datapermission.DataPermissionDialect;
import top.continew.starter.data.datapermission.DataScope;
import top.continew.starter.data.mf.it.entity.ItUser;
import top.continew.starter.data.mf.it.service.ItUserService;

import java.util.List;
import java.util.Set;

/**
 * MyBatis Flex 数据权限方言 PostgreSQL 集成测试：在真实 PostgreSQL 上验证数据库类型自动检测、
 * 数据权限 SQL 改写、参数绑定、关键字引用与分页执行。
 *
 * <p>种子数据：用户分属部门 10、10、20、30、11，部门 11 为部门 10 的子节点（ancestors
 * 含 10）；角色 R1 关联部门 10、20。各数据权限范围的期望行集互不相同，可据此判定真实
 * 改写语义。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@EnabledIfDockerAvailable
class DataMfDataPermissionPostgreSqlIT extends PostgreSqlSupport {

    /**
     * 未显式配置数据库类型时，自动从真实 PostgreSQL 数据源检测并注册方言；本部门及以下
     * 经 PostgreSQL 的 {@code position(concat(...))} 表达式命中子部门，且按逗号边界避免
     * 部门 1 误匹配部门 10 与 11。
     */
    @Test
    void shouldDetectPostgreSqlDbTypeAndRewriteDeptScopes() {
        this.runner().run(context -> {
            assertThat(FlexGlobalConfig.getDefaultConfig().getDbType())
                .isEqualTo(DbType.POSTGRE_SQL);
            assertThat(DialectFactory.getDialect())
                .isInstanceOf(DataPermissionDialect.class);
            ItUserService service = context.getBean(ItUserService.class);
            seedPermissionData();

            applyDataPermission(true, user("1", "10", role("R1", DataScope.DEPT)));
            List<ItUser> deptRows =
                service.listWithPermission(QueryWrapper.create().from(ItUser.class));
            assertThat(deptRows).extracting(ItUser::getId).containsExactlyInAnyOrder(1L, 2L);

            applyDataPermission(true, user("1", "10", role("R1", DataScope.DEPT_AND_CHILD)));
            List<ItUser> deptAndChildRows =
                service.listWithPermission(QueryWrapper.create().from(ItUser.class));
            assertThat(deptAndChildRows).extracting(ItUser::getId)
                .containsExactlyInAnyOrder(1L, 2L, 5L);

            applyDataPermission(true, user("1", "1", role("R1", DataScope.DEPT_AND_CHILD)));
            List<ItUser> prefixRows =
                service.listWithPermission(QueryWrapper.create().from(ItUser.class));
            assertThat(prefixRows).isEmpty();
        });
    }

    /**
     * 仅本人、自定义与全部范围在 PostgreSQL 上分别命中本人创建行、角色关联部门行与全部行。
     */
    @Test
    void shouldRewriteSelfCustomAndAllScopesOnPostgreSql() {
        this.runner().run(context -> {
            ItUserService service = context.getBean(ItUserService.class);
            seedPermissionData();

            applyDataPermission(true, user("1", "10", role("R1", DataScope.SELF)));
            List<ItUser> selfRows =
                service.listWithPermission(QueryWrapper.create().from(ItUser.class));
            assertThat(selfRows).extracting(ItUser::getId).containsExactly(1L);

            applyDataPermission(true, user("1", "10", role("R1", DataScope.CUSTOM)));
            List<ItUser> customRows =
                service.listWithPermission(QueryWrapper.create().from(ItUser.class));
            assertThat(customRows).extracting(ItUser::getId)
                .containsExactlyInAnyOrder(1L, 2L, 3L);

            applyDataPermission(true, user("1", "10", role("R1", DataScope.ALL)));
            List<ItUser> allRows =
                service.listWithPermission(QueryWrapper.create().from(ItUser.class));
            assertThat(allRows).extracting(ItUser::getId)
                .containsExactlyInAnyOrder(1L, 2L, 3L, 4L, 5L);
        });
    }

    /**
     * 身份字段与角色 ID 在 PostgreSQL 上全部参数化绑定，恶意值按字面量比较而不拼接 SQL。
     */
    @Test
    void shouldParameterizeIdentityValuesOnPostgreSql() {
        this.runner().run(context -> {
            ItUserService service = context.getBean(ItUserService.class);
            seedPermissionData();

            applyDataPermission(true,
                user("1", "10' OR '1'='1", role("R1", DataScope.DEPT)));
            List<ItUser> deptRows = service
                .listWithPermission(QueryWrapper.create().from(ItUser.class));
            assertThat(deptRows).isEmpty();

            applyDataPermission(true,
                user("1' OR '1'='1", "10", role("R1", DataScope.SELF)));
            List<ItUser> selfRows = service
                .listWithPermission(QueryWrapper.create().from(ItUser.class));
            assertThat(selfRows).isEmpty();

            applyDataPermission(true,
                user("1", "10) OR 1=1 --", role("R1", DataScope.DEPT_AND_CHILD)));
            List<ItUser> deptAndChildRows = service
                .listWithPermission(QueryWrapper.create().from(ItUser.class));
            assertThat(deptAndChildRows).isEmpty();

            applyDataPermission(true,
                user("1", "10", role("R1' OR '1'='1", DataScope.CUSTOM)));
            List<ItUser> customRows = service
                .listWithPermission(QueryWrapper.create().from(ItUser.class));
            assertThat(customRows).isEmpty();
        });
    }

    /**
     * PostgreSQL 上分页 count 与数据查询均携带数据权限条件，分页语法与双引号标识符实际执行通过。
     */
    @Test
    void shouldPageWithDataPermissionOnPostgreSql() {
        this.runner().run(context -> {
            ItUserService service = context.getBean(ItUserService.class);
            seedPermissionData();
            applyDataPermission(true, user("1", "10", role("R1", DataScope.DEPT_AND_CHILD)));

            Page<ItUser> first = service.pageWithPermission(new Page<>(1, 2),
                QueryWrapper.create().orderBy("id", true));
            assertThat(first.getTotalRow()).isEqualTo(3L);
            assertThat(first.getTotalPage()).isEqualTo(2L);
            assertThat(first.getRecords()).extracting(ItUser::getId).containsExactly(1L, 2L);

            Page<ItUser> second = service.pageWithPermission(new Page<>(2, 2),
                QueryWrapper.create().orderBy("id", true));
            assertThat(second.getRecords()).extracting(ItUser::getId).containsExactly(5L);

            Page<ItUser> overflow = service.pageWithPermission(new Page<>(9, 2),
                QueryWrapper.create().orderBy("id", true));
            assertThat(overflow.getRecords()).isEmpty();
            assertThat(overflow.getTotalRow()).isEqualTo(3L);
        });
    }

    /**
     * 预置数据权限种子数据：5 名用户、4 个部门（11 为 10 的子节点）、角色 R1 关联部门 10 与 20。
     */
    private static void seedPermissionData() {
        jdbc().update(
            "INSERT INTO mf_it_user (id, username, nickname, dept_id, create_user, deleted) VALUES "
                + "(1, 'junit_u1', '单元一号', 10, 1, 0), (2, 'junit_u2', '单元二号', 10, 2, 0), "
                + "(3, 'junit_u3', '管理一号', 20, 3, 0), (4, 'junit_u4', '管理二号', 30, 4, 0), "
                + "(5, 'junit_u5', '子部门号', 11, 5, 0)");
        jdbc().update(
            "INSERT INTO mf_it_dept (id, ancestors) VALUES (10, '0'), (11, '0,10'), (20, '0'), "
                + "(30, '0')");
        jdbc()
            .update("INSERT INTO mf_it_role_dept (role_id, dept_id) VALUES ('R1', 10), ('R1', 20)");
    }

    private static DataPermissionCurrentUser user(String userId, String deptId,
        DataPermissionCurrentUser.CurrentUserRole... roles) {
        DataPermissionCurrentUser user = new DataPermissionCurrentUser();
        user.setUserId(userId);
        user.setDeptId(deptId);
        user.setRoles(Set.of(roles));
        return user;
    }

    private static DataPermissionCurrentUser.CurrentUserRole role(String roleId,
        DataScope dataScope) {
        return new DataPermissionCurrentUser.CurrentUserRole(roleId, dataScope);
    }
}
