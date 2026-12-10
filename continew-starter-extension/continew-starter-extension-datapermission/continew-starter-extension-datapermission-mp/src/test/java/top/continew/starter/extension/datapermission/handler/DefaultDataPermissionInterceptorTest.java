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

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.plugins.IgnoreStrategy;
import com.baomidou.mybatisplus.core.plugins.InterceptorIgnoreHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.executor.Executor;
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
 * 默认数据权限拦截器测试：自定义 count 守卫遵循 MyBatis Plus 的忽略标记。
 *
 * <p>忽略标记命中时，父类 {@code DataPermissionInterceptor} 跳过 SQL 改写；守卫也必须跳过
 * 拒绝，否则原本明确豁免的语句会因 countId 被拦截。全局忽略由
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

    private static MybatisConfiguration configurationOf(Class<?> mapperClass) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.addMapper(mapperClass);
        return configuration;
    }

    private static void invoke(MybatisConfiguration configuration,
        Class<?> mapperClass,
        String methodName) {
        Page<Object> page = new Page<>(1, 10);
        page.setCountId("countUsers");
        try {
            new DefaultDataPermissionInterceptor(new DefaultDataPermissionHandler(
                new TestUserDataProvider()))
                .willDoQuery(null, configuration
                    .getMappedStatement(mapperClass.getName() + "." + methodName), page,
                    RowBounds.DEFAULT, Executor.NO_RESULT_HANDLER, null);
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

        @Override
        public boolean isFilter() {
            return true;
        }

        @Override
        public UserData getUserData() {
            return new UserData(1L, 10L, Set.of(new RoleData(100L, DataScope.DEPT)));
        }
    }
}
