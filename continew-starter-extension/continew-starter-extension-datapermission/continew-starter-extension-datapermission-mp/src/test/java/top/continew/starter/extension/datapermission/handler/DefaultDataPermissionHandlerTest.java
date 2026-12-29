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

package top.continew.starter.extension.datapermission.handler;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.schema.Column;
import org.apache.ibatis.annotations.Select;
import org.junit.jupiter.api.Test;
import top.continew.starter.extension.datapermission.annotation.DataPermission;
import top.continew.starter.extension.datapermission.enums.DataScope;
import top.continew.starter.extension.datapermission.exception.DataPermissionException;
import top.continew.starter.extension.datapermission.model.RoleData;
import top.continew.starter.extension.datapermission.model.UserData;
import top.continew.starter.extension.datapermission.provider.DataPermissionUserDataProvider;

import java.io.Serializable;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 默认数据权限处理器测试。
 *
 * <p>数据权限属于安全边界。用户上下文、Mapper 反射或表达式构造失败时必须中断查询，
 * 不能返回原始 {@code WHERE} 条件继续执行，否则会静默扩大数据可见范围。</p>
 *
 * <p>MyBatis 的 statement ID 只包含 Mapper 类名与方法名，同名重载无法逐签名区分，
 * 因此不同签名的解析结果必须一致；带注解与未注解混用或注解值不一致时必须拒绝。
 * 无注解的方法不读取用户上下文，合法初始化查询不会因缺少登录信息而失败。</p>
 *
 * @author Charles7c
 * @since 2.17.0
 */
class DefaultDataPermissionHandlerTest {

    private static final String ANNOTATED_STATEMENT = TestMapper.class.getName() + ".selectList";

    private static final UserData DEPT_USER_DATA =
        new UserData(1L, 10L, Set.of(new RoleData(100L, DataScope.DEPT)));

    @Test
    void shouldRejectInvalidUserData() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, null));

        assertThrows(DataPermissionException.class,
            () -> handler.getSqlSegment(null, ANNOTATED_STATEMENT));
    }

    @Test
    void shouldRejectUnknownMapper() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, null));
        String statementId = "example.missing.Mapper.selectList";

        DataPermissionException exception = assertThrows(DataPermissionException.class,
            () -> handler.getSqlSegment(null, statementId));

        assertTrue(exception.getMessage().contains(statementId), exception.getMessage());
    }

    @Test
    void shouldResolveAnnotationBeforeCheckingFilter() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new ExplodingFilterProvider());
        Expression where = new EqualsTo(new Column("id"), new LongValue(1));

        Expression result = handler.getSqlSegment(where,
            TestMapper.class.getName() + ".selectWithoutDataPermission");

        assertSame(where, result);
        assertFalse(handler
            .isFilterRequired(TestMapper.class.getName() + ".selectWithoutDataPermission"));
    }

    @Test
    void shouldNotReadUserContextForUnannotatedMethod() {
        CountingProvider provider = new CountingProvider(true, DEPT_USER_DATA);
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(provider);
        Expression where = new EqualsTo(new Column("id"), new LongValue(1));

        Expression result = handler.getSqlSegment(where,
            TestMapper.class.getName() + ".selectWithoutDataPermission");

        assertSame(where, result);
        assertEquals(0, provider.filterCalls);
        assertEquals(0, provider.userDataCalls);
    }

    @Test
    void shouldKeepWhereWhenFilteringIsDisabled() {
        CountingProvider provider = new CountingProvider(false, DEPT_USER_DATA);
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(provider);
        Expression where = new EqualsTo(new Column("id"), new LongValue(1));

        Expression result = handler.getSqlSegment(where, ANNOTATED_STATEMENT);

        assertSame(where, result);
        assertEquals(1, provider.filterCalls);
        assertEquals(0, provider.userDataCalls);
        assertFalse(handler.isFilterRequired(ANNOTATED_STATEMENT));
    }

    @Test
    void shouldReadUserContextOnceForAnnotatedMethod() {
        CountingProvider provider = new CountingProvider(true, DEPT_USER_DATA);
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(provider);

        Expression result = handler.getSqlSegment(null, ANNOTATED_STATEMENT);

        assertNotNull(result);
        assertEquals(1, provider.filterCalls);
        assertEquals(1, provider.userDataCalls);
        assertTrue(handler.isFilterRequired(ANNOTATED_STATEMENT));
    }

    @Test
    void shouldMergeIdenticalOverloadAnnotations() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));

        Expression result = handler.getSqlSegment(null,
            OverloadMapper.class.getName() + ".selectList");

        assertNotNull(result);
        assertTrue(result.toString().contains("alias.dept_id"), result.toString());
    }

    @Test
    void shouldRejectConflictingOverloadAnnotationsDeterministically() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));
        String statementId = ConflictingOverloadMapper.class.getName() + ".selectList";

        DataPermissionException first = assertThrows(DataPermissionException.class,
            () -> handler.getSqlSegment(null, statementId));
        DataPermissionException second = assertThrows(DataPermissionException.class,
            () -> handler.getSqlSegment(null, statementId));

        assertEquals(first.getMessage(), second.getMessage());
        assertTrue(first.getMessage().contains("Conflicting @DataPermission"),
            first.getMessage());
        assertTrue(first.getMessage().contains("first"), first.getMessage());
        assertTrue(first.getMessage().contains("second"), first.getMessage());
    }

    @Test
    void shouldRejectMixedOverloadAnnotations() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));
        String statementId = MixedOverloadMapper.class.getName() + ".selectList";

        DataPermissionException exception = assertThrows(DataPermissionException.class,
            () -> handler.getSqlSegment(null, statementId));

        assertTrue(exception.getMessage().contains("unannotated"), exception.getMessage());
    }

    @Test
    void shouldKeepUnannotatedOverrideUnprotected() {
        CountingProvider provider = new CountingProvider(true, DEPT_USER_DATA);
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(provider);
        Expression where = new EqualsTo(new Column("id"), new LongValue(1));

        Expression result =
            handler.getSqlSegment(where, ChildMapper.class.getName() + ".selectAll");

        assertSame(where, result);
        assertEquals(0, provider.filterCalls);
    }

    @Test
    void shouldApplyAnnotationFromParentMethod() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));

        Expression result = handler.getSqlSegment(null,
            ParentMapper.class.getName() + ".selectAll");

        assertNotNull(result);
        assertTrue(result.toString().contains("dept_id"), result.toString());
    }

    @Test
    void shouldApplyIdenticalOverrideAnnotation() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));

        Expression result = handler.getSqlSegment(null,
            ReannotatedChildMapper.class.getName() + ".selectAll");

        assertNotNull(result);
        assertTrue(result.toString().contains("dept_id"), result.toString());
    }

    @Test
    void shouldRejectConflictingOverrideAnnotation() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));

        String statementId = ConflictingChildMapper.class.getName() + ".selectAll";

        assertThrows(DataPermissionException.class,
            () -> handler.getSqlSegment(null, statementId));
    }

    @Test
    void shouldIgnoreDefaultStaticPrivateAndBridgeMethods() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));

        Expression result = handler.getSqlSegment(null,
            HelperMapper.class.getName() + ".selectList");

        assertNotNull(result);
        assertTrue(result.toString().contains("dept_id"), result.toString());
        assertFalse(result.toString().contains("helper_alias"), result.toString());

        Expression genericResult = handler.getSqlSegment(null,
            StringMapper.class.getName() + ".find");

        assertNotNull(genericResult);
        assertTrue(genericResult.toString().contains("dept_id"), genericResult.toString());
    }

    @Test
    void shouldRegisterAndFilterPublicStaticStatement() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(StaticMapper.class);
        String statementId = StaticMapper.class.getName() + ".selectStatic";
        assertTrue(configuration.hasStatement(statementId));

        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));
        Expression result = handler.getSqlSegment(null, statementId);

        assertNotNull(result);
        assertTrue(result.toString().contains("dept_id"), result.toString());
    }

    @Test
    void shouldExemptAnnotatedMethodsWhenFilteringIsDisabled() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(false, DEPT_USER_DATA));
        Expression where = new EqualsTo(new Column("id"), new LongValue(1));
        String statementId = ConflictingOverloadMapper.class.getName() + ".selectList";

        assertSame(where, handler.getSqlSegment(where, statementId));
        assertFalse(handler.isFilterRequired(statementId));
    }

    @Test
    void shouldNotFallBackToCountSuffixAnnotation() {
        CountingProvider provider = new CountingProvider(true, DEPT_USER_DATA);
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(provider);
        Expression where = new EqualsTo(new Column("id"), new LongValue(1));
        String statementId = CountSuffixedMapper.class.getName() + ".selectPage";
        String countStatementId = CountSuffixedMapper.class.getName() + ".selectPage_COUNT";

        Expression cold = handler.getSqlSegment(where, statementId);
        Expression count = handler.getSqlSegment(where, countStatementId);
        Expression hot = handler.getSqlSegment(where, statementId);

        assertSame(where, cold);
        assertSame(where, hot);
        assertNotNull(count);
        assertTrue(count.toString().contains("dept_id"), count.toString());
        assertEquals(1, provider.filterCalls);
        assertEquals(1, provider.userDataCalls);
    }

    @Test
    void shouldRejectMissingUserIdOrDeptIdOrRoles() {
        assertInvalidUserData(new UserData(null, 10L, Set.of(new RoleData(100L, DataScope.ALL))));
        assertInvalidUserData(new UserData(1L, null, Set.of(new RoleData(100L, DataScope.ALL))));
        assertInvalidUserData(new UserData(1L, 10L, Set.of()));
    }

    @Test
    void shouldRejectNullDataScopeRegardlessOfRoleOrder() {
        Set<RoleData> allFirst = new LinkedHashSet<>();
        allFirst.add(new RoleData(100L, DataScope.ALL));
        allFirst.add(new RoleData(101L, null));
        DefaultDataPermissionHandler allFirstHandler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, new UserData(1L, 10L, allFirst)));
        assertThrows(DataPermissionException.class,
            () -> allFirstHandler.getSqlSegment(null, ANNOTATED_STATEMENT));

        Set<RoleData> invalidFirst = new LinkedHashSet<>();
        invalidFirst.add(new RoleData(101L, null));
        invalidFirst.add(new RoleData(100L, DataScope.ALL));
        DefaultDataPermissionHandler invalidFirstHandler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, new UserData(1L, 10L, invalidFirst)));
        assertThrows(DataPermissionException.class,
            () -> invalidFirstHandler.getSqlSegment(null, ANNOTATED_STATEMENT));
    }

    @Test
    void shouldRejectNullRoleElement() {
        Set<RoleData> roles = new LinkedHashSet<>();
        roles.add(null);
        UserData userData = new UserData(1L, 10L, roles);
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, userData));

        assertThrows(DataPermissionException.class,
            () -> handler.getSqlSegment(null, ANNOTATED_STATEMENT));
    }

    @Test
    void shouldRejectCustomScopeWithoutRoleId() {
        UserData userData = new UserData(1L, 10L, Set.of(new RoleData(null, DataScope.CUSTOM)));
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, userData));

        assertThrows(DataPermissionException.class,
            () -> handler.getSqlSegment(null, ANNOTATED_STATEMENT));
    }

    @Test
    void shouldResolveAnnotatedBaseMapperOverloadsWithoutConflictingWithBaseMapper() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));

        String deleteStatementId = AdminStyleUserMapper.class.getName() + ".deleteById";
        Expression deleteSegment = handler.getSqlSegment(null, deleteStatementId);
        assertNotNull(deleteSegment);
        assertTrue(deleteSegment.toString().contains("dept_id"), deleteSegment.toString());
        assertTrue(handler.isFilterRequired(deleteStatementId));

        String selectStatementId = AdminStyleUserMapper.class.getName() + ".selectList";
        Expression selectSegment = handler.getSqlSegment(null, selectStatementId);
        assertNotNull(selectSegment);
        assertTrue(selectSegment.toString().contains("dept_id"), selectSegment.toString());
        assertTrue(handler.isFilterRequired(selectStatementId));
    }

    @Test
    void shouldResolveSingleAnnotatedBaseMapperOverload() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));

        String statementId = DirectBaseMapper.class.getName() + ".updateById";

        Expression result = handler.getSqlSegment(null, statementId);
        assertNotNull(result);
        assertTrue(result.toString().contains("dept_id"), result.toString());
        assertTrue(handler.isFilterRequired(statementId));
    }

    @Test
    void shouldKeepRejectingConflictingCustomOverloadsAlongsideBaseMapper() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));
        String statementId = ConflictingBaseMapperOverloadMapper.class.getName() + ".updateById";

        DataPermissionException exception = assertThrows(DataPermissionException.class,
            () -> handler.getSqlSegment(null, statementId));

        assertTrue(exception.getMessage().contains("Conflicting @DataPermission"),
            exception.getMessage());
    }

    @Test
    void shouldKeepBaseMapperUnprotectedOverrideUnprotected() {
        CountingProvider provider = new CountingProvider(true, DEPT_USER_DATA);
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(provider);
        Expression where = new EqualsTo(new Column("id"), new LongValue(1));

        Expression result = handler.getSqlSegment(where,
            UnannotatedBaseMapperOverride.class.getName() + ".deleteById");

        assertSame(where, result);
        assertEquals(0, provider.filterCalls);
        assertFalse(handler
            .isFilterRequired(UnannotatedBaseMapperOverride.class.getName() + ".deleteById"));
    }

    @Test
    void shouldRejectConflictingOverloadInFilterRequiredCheck() {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, DEPT_USER_DATA));

        String statementId = ConflictingOverloadMapper.class.getName() + ".selectList";

        assertThrows(DataPermissionException.class,
            () -> handler.isFilterRequired(statementId));
    }

    private static void assertInvalidUserData(UserData userData) {
        DefaultDataPermissionHandler handler = new DefaultDataPermissionHandler(
            new TestUserDataProvider(true, userData));
        assertThrows(DataPermissionException.class,
            () -> handler.getSqlSegment(null, ANNOTATED_STATEMENT));
    }

    interface TestMapper {

        @DataPermission
        void selectList();

        void selectWithoutDataPermission();
    }

    interface OverloadMapper {

        @DataPermission(tableAlias = "alias")
        void selectList();

        @DataPermission(tableAlias = "alias")
        void selectList(String id);
    }

    interface ConflictingOverloadMapper {

        @DataPermission(tableAlias = "first")
        void selectList();

        @DataPermission(tableAlias = "second")
        void selectList(String id);
    }

    interface MixedOverloadMapper {

        @DataPermission(tableAlias = "alias")
        void selectList();

        void selectList(String id);
    }

    interface CountSuffixedMapper {

        void selectPage();

        @DataPermission
        @SuppressWarnings({"checkstyle:MethodName", "checkstyle:AbbreviationAsWordInName"})
        long selectPage_COUNT();
    }

    interface ParentMapper {

        @DataPermission
        List<String> selectAll();
    }

    interface ChildMapper extends ParentMapper {

        @Override
        List<String> selectAll();
    }

    interface ReannotatedChildMapper extends ParentMapper {

        @Override
        @DataPermission
        List<String> selectAll();
    }

    interface ConflictingChildMapper extends ParentMapper {

        @Override
        @DataPermission(deptId = "other_dept")
        List<String> selectAll();
    }

    static class MapperEntity {
    }

    /**
     * 模拟 starter 提供的 {@code top.continew.starter.data.mapper.BaseMapper}：
     * 继承 MyBatis-Plus BaseMapper 并补充同名默认重载，与 Admin 业务 Mapper 继承层级一致。
     *
     * @param <T> 实体类
     */
    interface StarterStyleBaseMapper<T> extends BaseMapper<T> {

        default Object query() {
            throw new UnsupportedOperationException("Reflection-only mapper");
        }

        default Object lambdaQuery() {
            throw new UnsupportedOperationException("Reflection-only mapper");
        }

        default Object lambdaQuery(T entity) {
            throw new UnsupportedOperationException("Reflection-only mapper");
        }
    }

    interface AdminStyleDataPermissionMapper<T> extends StarterStyleBaseMapper<T> {

        @DataPermission
        @Override
        int deleteById(Serializable id);

        @DataPermission
        @Override
        List<T> selectList(Wrapper<T> queryWrapper);

        @DataPermission
        @Override
        List<T> selectList(IPage<T> page, Wrapper<T> queryWrapper);
    }

    interface AdminStyleUserMapper extends AdminStyleDataPermissionMapper<MapperEntity> {
    }

    interface DirectBaseMapper extends BaseMapper<MapperEntity> {

        @DataPermission
        @Override
        int updateById(MapperEntity entity);
    }

    interface ConflictingBaseMapperOverloadMapper extends BaseMapper<MapperEntity> {

        @DataPermission(tableAlias = "first")
        @Override
        int updateById(MapperEntity entity);

        @DataPermission(tableAlias = "second")
        int updateById(Serializable id);
    }

    interface UnannotatedBaseMapperOverride extends BaseMapper<MapperEntity> {

        @Override
        int deleteById(Serializable id);
    }

    interface HelperMapper {

        @DataPermission
        void selectList();

        @DataPermission(tableAlias = "helper_alias")
        static void selectList(String id) {
        }

        @DataPermission(tableAlias = "helper_alias")
        private void selectList(int id) {
        }

        @DataPermission(tableAlias = "helper_alias")
        default void selectList(Long id) {
        }
    }

    interface GenericMapper<T> {

        @DataPermission
        List<T> find(T id);
    }

    interface StringMapper extends GenericMapper<String> {

        @Override
        @DataPermission
        List<String> find(String id);
    }

    interface StaticMapper {

        @Select("SELECT 1")
        @DataPermission
        static List<String> selectStatic() {
            throw new UnsupportedOperationException("MyBatis executes the mapped statement");
        }
    }

    private record TestUserDataProvider(boolean filter,
        UserData userData) implements DataPermissionUserDataProvider {

        @Override
        public boolean isFilter() {
            return filter;
        }

        @Override
        public UserData getUserData() {
            return userData;
        }
    }

    private static final class CountingProvider implements DataPermissionUserDataProvider {

        private final boolean filter;
        private final UserData userData;
        private int filterCalls;
        private int userDataCalls;

        private CountingProvider(boolean filter, UserData userData) {
            this.filter = filter;
            this.userData = userData;
        }

        @Override
        public boolean isFilter() {
            filterCalls++;
            return filter;
        }

        @Override
        public UserData getUserData() {
            userDataCalls++;
            return userData;
        }
    }

    private static final class ExplodingFilterProvider implements DataPermissionUserDataProvider {

        @Override
        public boolean isFilter() {
            throw new AssertionError("isFilter must not be called for unannotated methods");
        }

        @Override
        public UserData getUserData() {
            throw new AssertionError("getUserData must not be called for unannotated methods");
        }
    }
}
