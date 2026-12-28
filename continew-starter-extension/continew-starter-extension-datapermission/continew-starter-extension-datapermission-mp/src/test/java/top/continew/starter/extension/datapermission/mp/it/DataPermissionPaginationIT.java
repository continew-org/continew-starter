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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.baomidou.mybatisplus.core.metadata.OrderItem;
import com.baomidou.mybatisplus.core.plugins.IgnoreStrategy;
import com.baomidou.mybatisplus.core.plugins.InterceptorIgnoreHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import top.continew.starter.extension.datapermission.enums.DataScope;
import top.continew.starter.extension.datapermission.exception.DataPermissionException;
import top.continew.starter.extension.datapermission.model.RoleData;
import top.continew.starter.extension.datapermission.model.UserData;
import top.continew.starter.extension.datapermission.mp.it.entity.ItDpUser;
import top.continew.starter.extension.datapermission.mp.it.mapper.ItDpIgnoredUserMapper;
import top.continew.starter.extension.datapermission.mp.it.mapper.ItDpUserMapper;

import java.util.List;
import java.util.Set;

/**
 * 数据权限与分页计数集成测试：自动 count 继承过滤条件，自定义 count 不能绕过数据范围。
 *
 * <p>种子用户：1、2 属部门 10，3 属部门 20，4 属部门 30，5 属部门 11（10 的子节点）；
 * 角色 100 关联部门 10 与 20，各范围期望行集互不相同。忽略与未保护用例以部门 20 构造用户
 * 数据，使主查询被错误改写时的过滤首页（仅 3）与未过滤首页（1、2）可区分。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@EnabledIfDockerAvailable
class DataPermissionPaginationIT extends MySqlSupport {

    @Test
    void shouldFilterDataAndAutoCountOnColdAndWarmCalls() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            Page<ItDpUser> cold = new Page<>(1, 2);
            cold.addOrder(OrderItem.asc("id"));
            mapper.selectPermissionUsersByPage(cold, "junit");
            assertThat(cold.getTotal()).isEqualTo(2);
            assertThat(cold.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L);

            Page<ItDpUser> warm = new Page<>(1, 2);
            warm.addOrder(OrderItem.asc("id"));
            mapper.selectPermissionUsersByPage(warm, "junit");
            assertThat(warm.getTotal()).isEqualTo(2);
            assertThat(warm.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L);

            List<QueryRecord> queries = executedQueries();
            assertThat(queries).anySatisfy(query -> {
                assertThat(query.id()).endsWith("selectPermissionUsersByPage_mpCount");
                assertThat(query.sql()).contains("dept_id = 10");
            });
        });
    }

    @Test
    void shouldKeepFilteredTotalWhenOrderChanges() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            Page<ItDpUser> page = new Page<>(1, 2);
            page.addOrder(OrderItem.desc("create_user"));
            mapper.selectPermissionUsersByPage(page, "junit");

            assertThat(page.getTotal()).isEqualTo(2);
            assertThat(page.getRecords()).extracting(ItDpUser::getId).containsExactly(2L, 1L);
        });
    }

    @Test
    void shouldFilterByTableAliasInJoinQuery() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            Page<ItDpUser> page = new Page<>(1, 2);
            page.addOrder(OrderItem.asc("u.id"));
            mapper.selectPermissionUsersByJoin(page);

            assertThat(page.getTotal()).isEqualTo(2);
            assertThat(page.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L);
            assertThat(executedQueries()).anySatisfy(query -> assertThat(query.sql())
                .contains("u.dept_id = 10"));
        });
    }

    @Test
    void shouldFilterEveryDataScope() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();

            assertPage(mapper, new UserData(1L, 10L, Set.of(new RoleData(100L, DataScope.SELF))),
                List.of(1L));
            assertPage(mapper, new UserData(1L, 10L, Set.of(new RoleData(100L, DataScope.DEPT))),
                List.of(1L, 2L));
            assertPage(mapper,
                new UserData(1L, 10L, Set.of(new RoleData(100L, DataScope.DEPT_AND_CHILD))),
                List.of(1L, 2L, 5L));
            assertPage(mapper, new UserData(1L, 10L, Set.of(new RoleData(100L, DataScope.CUSTOM))),
                List.of(1L, 2L, 3L));
            assertPage(mapper, new UserData(1L, 10L, Set.of(new RoleData(100L, DataScope.ALL))),
                List.of(1L, 2L, 3L, 4L, 5L));
        });
    }

    @Test
    void shouldCombineMultiRoleScopesWithOr() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, new UserData(3L, 30L,
                Set.of(new RoleData(100L, DataScope.DEPT), new RoleData(101L, DataScope.SELF))));

            Page<ItDpUser> page = new Page<>(1, 2);
            page.addOrder(OrderItem.asc("id"));
            mapper.selectPermissionUsersByPage(page, "junit");

            assertThat(page.getTotal()).isEqualTo(2);
            assertThat(page.getRecords()).extracting(ItDpUser::getId).containsExactly(3L, 4L);
        });
    }

    @Test
    void shouldAllowCustomCountWhenMethodIgnoresDataPermission() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(20L));

            Page<ItDpUser> page = new Page<>(1, 2);
            page.addOrder(OrderItem.asc("id"));
            page.setCountId("countUsersByName");
            mapper.selectPermissionUsersByPageIgnoringDataPermission(page, "junit");

            assertThat(page.getTotal()).isEqualTo(5);
            assertThat(page.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L);
            assertThat(executedQueries()).anySatisfy(query -> assertThat(query.id())
                .endsWith(".countUsersByName"))
                .noneMatch(query -> query.sql().contains("dept_id"));
        });
    }

    @Test
    void shouldAllowCustomCountWhenTypeIgnoresDataPermission() {
        this.runner().run(context -> {
            ItDpIgnoredUserMapper mapper = context.getBean(ItDpIgnoredUserMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(20L));

            Page<ItDpUser> page = new Page<>(1, 2);
            page.addOrder(OrderItem.asc("id"));
            page.setCountId("countUsersByName");
            mapper.selectPermissionUsersByPage(page, "junit");

            assertThat(page.getTotal()).isEqualTo(5);
            assertThat(page.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L);
            assertThat(executedQueries()).anySatisfy(query -> assertThat(query.id())
                .endsWith(".countUsersByName"))
                .noneMatch(query -> query.sql().contains("dept_id"));
        });
    }

    @Test
    void shouldAllowCustomCountWhenGloballyIgnored() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(20L));

            Page<ItDpUser> page = new Page<>(1, 2);
            page.addOrder(OrderItem.asc("id"));
            page.setCountId("countUsersByName");
            InterceptorIgnoreHelper.execute(
                IgnoreStrategy.builder().dataPermission(true).build(),
                () -> mapper.selectPermissionUsersByPage(page, "junit"));

            assertThat(page.getTotal()).isEqualTo(5);
            assertThat(page.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L);
            assertThat(executedQueries()).anySatisfy(query -> assertThat(query.id())
                .endsWith(".countUsersByName"))
                .noneMatch(query -> query.sql().contains("dept_id"));
        });
    }

    @Test
    void shouldApplyDataPermissionToPublicStaticStatement() {
        this.runner().run(context -> {
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            SqlSessionFactory sqlSessionFactory = context.getBean(SqlSessionFactory.class);
            List<ItDpUser> records;
            try (SqlSession session = sqlSessionFactory.openSession(true)) {
                records = session.selectList(ItDpUserMapper.class.getName()
                    + ".selectStaticPermissionUsers");
            }

            assertThat(records).extracting(ItDpUser::getId).containsExactly(1L, 2L);
            assertThat(executedQueries()).anySatisfy(query -> {
                assertThat(query.id()).endsWith(".selectStaticPermissionUsers");
                assertThat(query.sql()).contains("dept_id = 10");
            });
        });
    }

    @Test
    void shouldRejectProtectedCustomCountBeforeCountExecution() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            Page<ItDpUser> page = new Page<>(1, 2);
            page.setCountId("countUsersByName");
            assertThatThrownBy(() -> mapper.selectPermissionUsersByPage(page, "junit"))
                .hasRootCauseInstanceOf(DataPermissionException.class)
                .rootCause()
                .hasMessageContaining("Remove countId from the page");

            assertThat(page.getTotal()).isZero();
            assertThat(executedQueries()).isEmpty();
        });
    }

    @Test
    void shouldRejectProtectedCustomCountEvenWhenCountMethodIsAnnotated() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            Page<ItDpUser> page = new Page<>(1, 2);
            page.setCountId("countPermissionUsersByName");
            assertThatThrownBy(() -> mapper.selectPermissionUsersByPage(page, "junit"))
                .hasRootCauseInstanceOf(DataPermissionException.class)
                .rootCause()
                .hasMessageContaining("Remove countId from the page");
            assertThat(executedQueries()).isEmpty();
        });
    }

    @Test
    void shouldAllowCustomCountForUnprotectedQuery() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(20L));

            Page<ItDpUser> page = new Page<>(1, 2);
            page.addOrder(OrderItem.asc("id"));
            page.setCountId("countAllUsers");
            mapper.selectUnrestrictedUsersByPage(page);

            assertThat(page.getTotal()).isEqualTo(5);
            assertThat(page.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L);
            assertThat(executedQueries())
                .anySatisfy(query -> assertThat(query.id()).endsWith(".countAllUsers"))
                .noneMatch(query -> query.sql().contains("dept_id"));
        });
    }

    @Test
    void shouldAllowProtectedQueryWithoutCount() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, deptUser(10L));

            Page<ItDpUser> page = new Page<>(1, 2);
            page.addOrder(OrderItem.asc("id"));
            page.setSearchCount(false);
            page.setCountId("countUsersByName");
            mapper.selectPermissionUsersByPage(page, "junit");

            assertThat(page.getTotal()).isZero();
            assertThat(page.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L);
            assertThat(executedQueries())
                .anySatisfy(query -> {
                    assertThat(query.id()).endsWith(".selectPermissionUsersByPage");
                    assertThat(query.sql()).contains("dept_id = 10");
                })
                .noneMatch(query -> query.sql().toUpperCase().contains("COUNT("));
        });
    }

    @Test
    void shouldRejectMissingIdentityBeforeQueryExecution() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, null);

            Page<ItDpUser> page = new Page<>(1, 2);
            assertThatThrownBy(() -> mapper.selectPermissionUsersByPage(page, "junit"))
                .hasRootCauseInstanceOf(DataPermissionException.class)
                .rootCause()
                .hasMessageContaining("Invalid user data: User data is null");
            assertThat(executedQueries()).isEmpty();
        });
    }

    @Test
    void shouldKeepUnprotectedQueryWorkingWithoutIdentity() {
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            applyUserData(true, null);

            Page<ItDpUser> page = new Page<>(1, 2);
            page.addOrder(OrderItem.asc("id"));
            page.setCountId("countAllUsers");
            mapper.selectUnrestrictedUsersByPage(page);

            assertThat(page.getTotal()).isEqualTo(5);
            assertThat(page.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L);
        });
    }

    @Test
    void shouldApplyTenantFilterTogetherWithDataPermission() {
        enableTenantFilter();
        this.runner().run(context -> {
            ItDpUserMapper mapper = context.getBean(ItDpUserMapper.class);
            seedPermissionData();
            executeUpdate(
                "INSERT INTO dp_it_user (id, username, dept_id, create_user, tenant_id) VALUES "
                    + "(6, 'junit_u6', 10, 6, 2)");

            applyUserData(true, new UserData(1L, 10L, Set.of(new RoleData(100L, DataScope.ALL))));
            Page<ItDpUser> all = new Page<>(1, 10);
            all.addOrder(OrderItem.asc("id"));
            mapper.selectPermissionUsersByPage(all, "junit");
            assertThat(all.getTotal()).isEqualTo(5);
            assertThat(all.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L, 3L,
                4L, 5L);
            assertThat(executedQueries()).anySatisfy(query -> assertThat(query.sql())
                .contains("tenant_id = 1"));

            applyUserData(true, deptUser(10L));
            Page<ItDpUser> dept = new Page<>(1, 10);
            dept.addOrder(OrderItem.asc("id"));
            mapper.selectPermissionUsersByPage(dept, "junit");
            assertThat(dept.getTotal()).isEqualTo(2);
            assertThat(dept.getRecords()).extracting(ItDpUser::getId).containsExactly(1L, 2L);
        });
    }

    private static UserData deptUser(Long deptId) {
        return new UserData(1L, deptId, Set.of(new RoleData(100L, DataScope.DEPT)));
    }

    private static void assertPage(ItDpUserMapper mapper,
        UserData userData,
        List<Long> expectedIds) {
        applyUserData(true, userData);
        Page<ItDpUser> page = new Page<>(1, 10);
        page.addOrder(OrderItem.asc("id"));
        mapper.selectPermissionUsersByPage(page, "junit");
        assertThat(page.getTotal()).isEqualTo(expectedIds.size());
        assertThat(page.getRecords()).extracting(ItDpUser::getId)
            .containsExactlyElementsOf(expectedIds);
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
