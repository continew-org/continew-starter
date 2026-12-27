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

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.core.plugins.InterceptorIgnoreHelper;
import com.baomidou.mybatisplus.core.toolkit.ParameterUtils;
import com.baomidou.mybatisplus.core.toolkit.StringUtils;
import com.baomidou.mybatisplus.extension.plugins.handler.DataPermissionHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import top.continew.starter.extension.datapermission.exception.DataPermissionException;

import java.sql.SQLException;

/**
 * 默认数据权限拦截器
 *
 * <p>受保护方法的自定义 count 语句由分页插件直接执行，不经过数据权限的 SQL 改写，无法继承原查询
 * 条件。这里在分页插件执行 count 之前拒绝该组合；标准装配将数据权限插件置于分页插件之前。</p>
 *
 * <p>被 {@code @InterceptorIgnore(dataPermission = "true")} 或线程级全局忽略豁免的语句既不拒绝
 * 也不改写，与父类的跳过语义保持一致。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
public final class DefaultDataPermissionInterceptor extends DataPermissionInterceptor {

    /**
     * 创建默认数据权限拦截器
     *
     * <p>自定义 count 守卫仅在使用 {@link DefaultDataPermissionHandler} 时生效。替换为自定义
     * {@code DataPermissionHandler} 时，守卫不介入，由实现自行保证 count 语句的数据范围。</p>
     *
     * @param dataPermissionHandler 数据权限处理器
     * @since 3.1.0
     */
    public DefaultDataPermissionInterceptor(DataPermissionHandler dataPermissionHandler) {
        super(dataPermissionHandler);
    }

    @Override
    public boolean willDoQuery(Executor executor,
        MappedStatement mappedStatement,
        Object parameter,
        RowBounds rowBounds,
        ResultHandler resultHandler,
        BoundSql boundSql) throws SQLException {
        this.rejectUnsafeCustomCount(mappedStatement, parameter, resultHandler);
        return super.willDoQuery(executor, mappedStatement, parameter, rowBounds, resultHandler,
            boundSql);
    }

    /**
     * 拒绝受保护方法的自定义 count 语句
     *
     * <p>条件与分页插件的 count 执行条件一致：分页参数存在、允许计数、同步查询且配置了
     * countId。此时 count 语句将绕过数据权限单独执行。忽略标记命中时不拒绝，与父类跳过
     * 数据权限改写的语义一致。</p>
     *
     * <p>countId 无法解析到已有语句时，分页插件会告警并回退到自动 count；守卫不区分有效
     * 与无效 countId，受保护查询配置任意非空 countId 一律失败关闭，避免依赖回退链路中的
     * 查询改写保证。</p>
     *
     * @param mappedStatement 当前语句
     * @param parameter       查询参数
     * @param resultHandler   结果处理器
     */
    private void rejectUnsafeCustomCount(MappedStatement mappedStatement,
        Object parameter,
        ResultHandler resultHandler) {
        DataPermissionHandler dataPermissionHandler = this.getDataPermissionHandler();
        if (!(dataPermissionHandler instanceof DefaultDataPermissionHandler defaultHandler)) {
            return;
        }
        IPage<?> page = ParameterUtils.findPage(parameter).orElse(null);
        if (page == null || page.getSize() < 0 || !page.searchCount()
            || resultHandler != Executor.NO_RESULT_HANDLER || StringUtils.isBlank(page
                .countId())) {
            return;
        }
        if (InterceptorIgnoreHelper.willIgnoreDataPermission(mappedStatement.getId())) {
            return;
        }
        if (!defaultHandler.isFilterRequired(mappedStatement.getId())) {
            return;
        }
        throw new DataPermissionException("Custom count statement '" + page.countId() + "' for '"
            + mappedStatement.getId()
            + "' executes outside the data permission filter. Remove countId from the page to use "
            + "the filtered automatic count, or set searchCount(false) and query the total "
            + "separately");
    }
}
