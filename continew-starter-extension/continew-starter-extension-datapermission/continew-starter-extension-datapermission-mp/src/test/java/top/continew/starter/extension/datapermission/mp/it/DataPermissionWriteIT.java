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

package top.continew.starter.extension.datapermission.mp.it;

import static org.assertj.core.api.Assertions.assertThat;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import top.continew.starter.extension.datapermission.enums.DataScope;
import top.continew.starter.extension.datapermission.model.RoleData;
import top.continew.starter.extension.datapermission.model.UserData;
import top.continew.starter.extension.datapermission.mp.it.entity.ItDpUser;
import top.continew.starter.extension.datapermission.mp.it.mapper.ItDpWriteMapper;

import java.util.List;
import java.util.Set;

/**
 * 数据权限写操作集成测试：{@code BaseMapper} 写方法重写并标注 {@code @DataPermission} 后，数据
 * 范围条件被拼入真实 UPDATE/DELETE 语句，范围外数据保持原值或不被删除。
 *
 * <p>种子用户：1、2 属部门 10，3 属部门 20，4 属部门 30，5 属部门 11（10 的子节点）。当前用户
 * 部门为 10、角色数据范围为当前部门，未过滤时写操作会命中全部行。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@EnabledIfDockerAvailable
class DataPermissionWriteIT extends MySqlSupport {

    @Test
    void shouldConstrainUpdateByIdToDataScope() {
        this.runner().run(context -> {
            ItDpWriteMapper mapper = context.getBean(ItDpWriteMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            ItDpUser outOfScope = user(3L, "updated_u3");
            assertThat(mapper.updateById(outOfScope)).isZero();
            assertThat(rawUserRow(3L).get("username")).isEqualTo("junit_u3");

            ItDpUser inScope = user(1L, "updated_u1");
            assertThat(mapper.updateById(inScope)).isEqualTo(1);
            assertThat(rawUserRow(1L).get("username")).isEqualTo("updated_u1");

            assertThat(executedQueries()).anySatisfy(query -> {
                assertThat(query.id()).endsWith(".updateById");
                assertThat(normalizeSql(query.sql())).contains("dept_id=10");
            });
        });
    }

    @Test
    void shouldConstrainUpdateEntityByWrapperToDataScope() {
        this.runner().run(context -> {
            ItDpWriteMapper mapper = context.getBean(ItDpWriteMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            ItDpUser entity = new ItDpUser();
            entity.setUsername("bulk_entity");
            int affected = mapper.update(entity, Wrappers.<ItDpUser>lambdaQuery()
                .likeRight(ItDpUser::getUsername, "junit"));

            assertThat(affected).isEqualTo(2);
            assertThat(rawUserRow(1L).get("username")).isEqualTo("bulk_entity");
            assertThat(rawUserRow(2L).get("username")).isEqualTo("bulk_entity");
            assertThat(rawUserRow(3L).get("username")).isEqualTo("junit_u3");
            assertThat(rawUserRow(4L).get("username")).isEqualTo("junit_u4");
            assertThat(rawUserRow(5L).get("username")).isEqualTo("junit_u5");
            assertThat(executedQueries()).anySatisfy(query -> {
                assertThat(query.id()).endsWith(".update");
                assertThat(normalizeSql(query.sql())).contains("dept_id=10");
            });
        });
    }

    @Test
    void shouldConstrainUpdateByWrapperToDataScope() {
        this.runner().run(context -> {
            ItDpWriteMapper mapper = context.getBean(ItDpWriteMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            int affected = mapper.update(Wrappers.<ItDpUser>lambdaUpdate()
                .set(ItDpUser::getUsername, "bulk_wrapper")
                .likeRight(ItDpUser::getUsername, "junit"));

            assertThat(affected).isEqualTo(2);
            assertThat(rawUserRow(1L).get("username")).isEqualTo("bulk_wrapper");
            assertThat(rawUserRow(2L).get("username")).isEqualTo("bulk_wrapper");
            assertThat(rawUserRow(3L).get("username")).isEqualTo("junit_u3");
            assertThat(rawUserRow(4L).get("username")).isEqualTo("junit_u4");
            assertThat(rawUserRow(5L).get("username")).isEqualTo("junit_u5");
            assertThat(executedQueries()).anySatisfy(query -> {
                assertThat(query.id()).endsWith(".update");
                assertThat(normalizeSql(query.sql())).contains("dept_id=10");
            });
        });
    }

    @Test
    void shouldConstrainDeleteByIdToDataScope() {
        this.runner().run(context -> {
            ItDpWriteMapper mapper = context.getBean(ItDpWriteMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            assertThat(mapper.deleteById(3L)).isZero();
            assertThat(rawUserRow(3L)).isNotEmpty();

            assertThat(mapper.deleteById(1L)).isEqualTo(1);
            assertThat(rawUserRow(1L)).isEmpty();

            assertThat(executedQueries()).anySatisfy(query -> {
                assertThat(query.id()).endsWith(".deleteById");
                assertThat(normalizeSql(query.sql())).contains("dept_id=10");
            });
        });
    }

    @Test
    void shouldConstrainDeleteByWrapperToDataScope() {
        this.runner().run(context -> {
            ItDpWriteMapper mapper = context.getBean(ItDpWriteMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            int affected = mapper
                .delete(Wrappers.<ItDpUser>lambdaQuery().likeRight(ItDpUser::getUsername, "junit"));

            assertThat(affected).isEqualTo(2);
            assertThat(rawUserRow(1L)).isEmpty();
            assertThat(rawUserRow(2L)).isEmpty();
            assertThat(rawUserRow(3L)).isNotEmpty();
            assertThat(rawUserRow(4L)).isNotEmpty();
            assertThat(rawUserRow(5L)).isNotEmpty();
            assertThat(executedQueries()).anySatisfy(query -> {
                assertThat(query.id()).endsWith(".delete");
                assertThat(normalizeSql(query.sql())).contains("dept_id=10");
            });
        });
    }

    @Test
    void shouldConstrainDeleteByIdsToDataScope() {
        this.runner().run(context -> {
            ItDpWriteMapper mapper = context.getBean(ItDpWriteMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            int affected = mapper.deleteByIds(List.of(1L, 3L));

            assertThat(affected).isEqualTo(1);
            assertThat(rawUserRow(1L)).isEmpty();
            assertThat(rawUserRow(3L)).isNotEmpty();
            assertThat(executedQueries()).anySatisfy(query -> {
                assertThat(query.id()).endsWith(".deleteByIds");
                assertThat(normalizeSql(query.sql())).contains("dept_id=10");
            });
        });
    }

    /**
     * 去除 SQL 中的所有空白，避免断言依赖 JSqlParser 的空格格式。
     *
     * @param sql SQL 文本
     * @return 去除空白后的 SQL
     */
    private static String normalizeSql(String sql) {
        return sql.replaceAll("\\s+", "");
    }

    private static ItDpUser user(Long id, String username) {
        ItDpUser user = new ItDpUser();
        user.setId(id);
        user.setUsername(username);
        return user;
    }

    private static UserData deptUser(Long deptId) {
        return new UserData(1L, deptId, Set.of(new RoleData(100L, DataScope.DEPT)));
    }

    private static void seedPermissionData() {
        executeUpdate("INSERT INTO dp_it_user (id, username, dept_id, create_user) VALUES "
            + "(1, 'junit_u1', 10, 1), (2, 'junit_u2', 10, 2), (3, 'junit_u3', 20, 3), "
            + "(4, 'junit_u4', 30, 4), (5, 'junit_u5', 11, 5)");
        executeUpdate(
            "INSERT INTO dp_it_dept (id, ancestors) VALUES (10, '0'), (11, '0,10'), (20, '0'), (30, '0')");
        executeUpdate("INSERT INTO dp_it_role_dept (role_id, dept_id) VALUES (100, 10), (100, 20)");
    }
}
