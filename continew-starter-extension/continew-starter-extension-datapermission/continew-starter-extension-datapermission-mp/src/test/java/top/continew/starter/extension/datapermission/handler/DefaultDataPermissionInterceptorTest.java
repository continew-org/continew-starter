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

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.plugins.IgnoreStrategy;
import com.baomidou.mybatisplus.core.plugins.InterceptorIgnoreHelper;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.junit.jupiter.api.Test;
import top.continew.starter.extension.datapermission.annotation.DataPermission;
import top.continew.starter.extension.datapermission.enums.DataScope;
import top.continew.starter.extension.datapermission.exception.DataPermissionException;
import top.continew.starter.extension.datapermission.model.RoleData;
import top.continew.starter.extension.datapermission.model.UserData;
import top.continew.starter.extension.datapermission.provider.DataPermissionUserDataProvider;

import java.sql.SQLException;
import java.util.List;
import java.util.Set;

/**
 * 默认数据权限拦截器测试：自定义 count 守卫的豁免边界与失败关闭。
 *
 * <p>守卫条件与分页插件的 count 执行条件一致，命中任一豁免（忽略标记、自定义处理器、
 * 无分页参数、负 pageSize、searchCount(false)、自定义 resultHandler、未配置 countId、
 * isFilter() 为 false 或未注解语句）时不拒绝；
 * 受保护查询配置任意非空 countId（含无法解析的语句）一律拒绝。忽略标记命中时，父类
 * {@code DataPermissionInterceptor} 跳过 SQL 改写；守卫也必须跳过拒绝，否则原本明确
 * 豁免的语句会因 countId 被拦截。全局忽略由
 * {@link InterceptorIgnoreHelper#execute(IgnoreStrategy, Runnable)} 设置线程级策略，
 * MyBatis Plus 3.5.18.1 未提供对应的配置键。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
class DefaultDataPermissionInterceptorTest {

    @Test
    void shouldAllowCustomCountForMethodLevelIgnore() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);

        assertDoesNotThrow(() -> invoke(configuration, MethodIgnoredMapper.class,
            "selectIgnored"));
    }

    @Test
    void shouldAllowCustomCountForTypeLevelIgnore() {
        MybatisConfiguration configuration = configurationOf(TypeIgnoredMapper.class);

        assertDoesNotThrow(() -> invoke(configuration, TypeIgnoredMapper.class, "selectUsers"));
    }

    @Test
    void shouldAllowCustomCountForThreadLevelIgnore() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);

        assertDoesNotThrow(() -> InterceptorIgnoreHelper.execute(
            IgnoreStrategy.builder().dataPermission(true).build(),
            () -> invoke(configuration, MethodIgnoredMapper.class, "selectProtected")));
    }

    @Test
    void shouldRejectCustomCountWithoutIgnore() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);

        assertThrows(DataPermissionException.class,
            () -> invoke(configuration, MethodIgnoredMapper.class, "selectProtected"));
    }

    @Test
    void shouldKeepMethodLevelIgnoreScopedToItsStatement() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);

        assertDoesNotThrow(() -> invoke(configuration, MethodIgnoredMapper.class,
            "selectIgnored"));
        assertThrows(DataPermissionException.class,
            () -> invoke(configuration, MethodIgnoredMapper.class, "selectProtected"));
    }

    @Test
    void shouldNotGuardForCustomDataPermissionHandler() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);
        DataPermissionInterceptor interceptor = new DefaultDataPermissionInterceptor(
            (where, mappedStatementId) -> where);

        assertDoesNotThrow(() -> invoke(configuration, MethodIgnoredMapper.class,
            "selectProtected", interceptor, pageWithCountId("countUsers"),
            Executor.NO_RESULT_HANDLER));
    }

    @Test
    void shouldAllowCustomCountForNegativePageSize() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);
        Page<Object> page = new Page<>(1, -1);
        page.setCountId("countUsers");

        assertDoesNotThrow(() -> invoke(configuration, MethodIgnoredMapper.class,
            "selectProtected", interceptorOf(new TestUserDataProvider()), page,
            Executor.NO_RESULT_HANDLER));
    }

    @Test
    void shouldAllowCustomCountWhenSearchCountDisabled() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);
        Page<Object> page = new Page<>(1, 10);
        page.setCountId("countUsers");
        page.setSearchCount(false);

        assertDoesNotThrow(() -> invoke(configuration, MethodIgnoredMapper.class,
            "selectProtected", interceptorOf(new TestUserDataProvider()), page,
            Executor.NO_RESULT_HANDLER));
    }

    @Test
    void shouldAllowCustomCountForCustomResultHandler() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);
        ResultHandler<Object> resultHandler = resultContext -> {
        };

        assertDoesNotThrow(() -> invoke(configuration, MethodIgnoredMapper.class,
            "selectProtected", interceptorOf(new TestUserDataProvider()),
            pageWithCountId("countUsers"), resultHandler));
    }

    @Test
    void shouldAllowCustomCountWhenFilteringDisabled() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);

        assertDoesNotThrow(() -> invoke(configuration, MethodIgnoredMapper.class,
            "selectProtected", interceptorOf(new TestUserDataProvider(false)),
            pageWithCountId("countUsers"), Executor.NO_RESULT_HANDLER));
    }

    @Test
    void shouldRejectUnresolvableCountId() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);
        DataPermissionInterceptor interceptor = interceptorOf(new TestUserDataProvider());
        Page<Object> page = pageWithCountId("countMissingStatement");

        DataPermissionException exception = assertThrows(DataPermissionException.class,
            () -> invoke(configuration, MethodIgnoredMapper.class, "selectProtected",
                interceptor, page, Executor.NO_RESULT_HANDLER));

        assertTrue(exception.getMessage().contains("Remove countId from the page"),
            exception.getMessage());
    }

    @Test
    void shouldAllowCustomCountWhenPageAbsent() throws SQLException {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);
        DataPermissionInterceptor interceptor = interceptorOf(new TestUserDataProvider());

        assertTrue(interceptor.willDoQuery(null, configuration
            .getMappedStatement(MethodIgnoredMapper.class.getName() + ".selectProtected"),
            "notAPageParameter", RowBounds.DEFAULT, Executor.NO_RESULT_HANDLER, null));
    }

    @Test
    void shouldAllowCustomCountWithoutCountId() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);

        assertDoesNotThrow(() -> invoke(configuration, MethodIgnoredMapper.class,
            "selectProtected", interceptorOf(new TestUserDataProvider()),
            new Page<>(1, 10), Executor.NO_RESULT_HANDLER));
    }

    @Test
    void shouldAllowCustomCountForUnannotatedStatement() {
        MybatisConfiguration configuration = configurationOf(MethodIgnoredMapper.class);

        assertDoesNotThrow(() -> invoke(configuration, MethodIgnoredMapper.class,
            "countUsers", interceptorOf(new TestUserDataProvider()),
            pageWithCountId("countUsers"), Executor.NO_RESULT_HANDLER));
    }

    private static Page<Object> pageWithCountId(String countId) {
        Page<Object> page = new Page<>(1, 10);
        page.setCountId(countId);
        return page;
    }

    private static DataPermissionInterceptor interceptorOf(
        DataPermissionUserDataProvider provider) {
        return new DefaultDataPermissionInterceptor(
            new DefaultDataPermissionHandler(provider));
    }

    private static MybatisConfiguration configurationOf(Class<?> mapperClass) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(mapperClass);
        return configuration;
    }

    private static void invoke(MybatisConfiguration configuration,
        Class<?> mapperClass,
        String methodName) {
        invoke(configuration, mapperClass, methodName, interceptorOf(
            new TestUserDataProvider()), pageWithCountId("countUsers"),
            Executor.NO_RESULT_HANDLER);
    }

    private static void invoke(MybatisConfiguration configuration,
        Class<?> mapperClass,
        String methodName,
        DataPermissionInterceptor interceptor,
        IPage<?> page,
        ResultHandler<?> resultHandler) {
        try {
            interceptor.willDoQuery(null, configuration
                .getMappedStatement(mapperClass.getName() + "." + methodName), page,
                RowBounds.DEFAULT, resultHandler, null);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    interface MethodIgnoredMapper {

        @Select("SELECT 1")
        @DataPermission
        @InterceptorIgnore(dataPermission = "true")
        List<Object> selectIgnored(IPage<Object> page);

        @Select("SELECT 1")
        @DataPermission
        List<Object> selectProtected(IPage<Object> page);

        @Select("SELECT COUNT(*) FROM dp_it_user")
        long countUsers();
    }

    @InterceptorIgnore(dataPermission = "true")
    interface TypeIgnoredMapper {

        @Select("SELECT 1")
        @DataPermission
        List<Object> selectUsers(IPage<Object> page);
    }

    private static final class TestUserDataProvider implements DataPermissionUserDataProvider {

        private final boolean filter;

        private TestUserDataProvider() {
            this(true);
        }

        private TestUserDataProvider(boolean filter) {
            this.filter = filter;
        }

        @Override
        public boolean isFilter() {
            return filter;
        }

        @Override
        public UserData getUserData() {
            return new UserData(1L, 10L, Set.of(new RoleData(100L, DataScope.DEPT)));
        }
    }
}
