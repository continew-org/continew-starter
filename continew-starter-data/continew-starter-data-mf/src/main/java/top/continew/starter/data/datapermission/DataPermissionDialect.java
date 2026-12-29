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

import cn.hutool.core.text.CharSequenceUtil;
import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.dialect.KeywordWrap;
import com.mybatisflex.core.dialect.LimitOffsetProcessor;
import com.mybatisflex.core.dialect.impl.CommonsDialectImpl;
import com.mybatisflex.core.query.Brackets;
import com.mybatisflex.core.query.CPI;
import com.mybatisflex.core.query.QueryColumn;
import com.mybatisflex.core.query.QueryCondition;
import com.mybatisflex.core.query.QueryWrapper;

import java.util.EnumSet;
import java.util.Set;

/**
 * 数据权限处理器实现类
 *
 * @author <a href="https://mybatis-flex.com/zh/core/data-permission.html">数据权限</a>
 * @author hellokaton
 * @since 2.0.2
 */
public class DataPermissionDialect extends CommonsDialectImpl {

    private static final String DATA_PERMISSION_APPLIED_KEY =
        DataPermissionDialect.class.getName() + ".APPLIED";

    private final DataPermissionFilter dataPermissionFilter;
    private final DbType dbType;

    /**
     * 使用默认 MySQL 方言构造数据权限处理器
     *
     * @param dataPermissionFilter 数据权限过滤器
     */
    public DataPermissionDialect(DataPermissionFilter dataPermissionFilter) {
        this(dataPermissionFilter, DbType.MYSQL);
    }

    /**
     * 构造指定数据库方言类型的数据权限处理器
     *
     * @param dataPermissionFilter 数据权限过滤器
     * @param dbType               数据库类型，不能为空
     * @since 3.1.0
     */
    public DataPermissionDialect(DataPermissionFilter dataPermissionFilter, DbType dbType) {
        super(resolveKeywordWrap(dbType), resolveLimitOffsetProcessor(dbType));
        this.dataPermissionFilter = dataPermissionFilter;
        this.dbType = dbType;
    }

    @Override
    public String forSelectByQuery(QueryWrapper queryWrapper) {
        if (shouldSkip(queryWrapper)) {
            return super.forSelectByQuery(queryWrapper);
        }
        DataPermission dataPermission = DataPermissionAspect.currentDataPermission();
        if (dataPermission == null) {
            return super.forSelectByQuery(queryWrapper);
        }
        DataPermissionCurrentUser currentUser = resolveCurrentUser();
        if (isAllScope(currentUser.getRoles())) {
            return super.forSelectByQuery(queryWrapper);
        }
        applyCondition(queryWrapper, dataPermission, currentUser);
        return super.forSelectByQuery(queryWrapper);
    }

    /**
     * 判断是否跳过数据权限处理（未开启过滤或当前查询已应用数据权限）
     *
     * @param queryWrapper 查询条件封装对象
     * @return 是否跳过
     */
    private boolean shouldSkip(QueryWrapper queryWrapper) {
        return !dataPermissionFilter.isFilter() || Boolean.TRUE.equals(CPI
            .getContext(queryWrapper, DATA_PERMISSION_APPLIED_KEY));
    }

    /**
     * 解析当前用户信息并校验用户与角色非空
     *
     * @return 当前用户信息
     */
    private DataPermissionCurrentUser resolveCurrentUser() {
        DataPermissionCurrentUser currentUser = dataPermissionFilter.getCurrentUser();
        if (currentUser == null) {
            throw new IllegalStateException("Data permission current user must not be null");
        }
        Set<DataPermissionCurrentUser.CurrentUserRole> roles = currentUser.getRoles();
        if (roles == null || roles.isEmpty()) {
            throw new IllegalStateException("Data permission roles must not be empty");
        }
        return currentUser;
    }

    /**
     * 判断角色集合中是否存在全量数据权限
     *
     * @param roles 当前用户角色集合
     * @return 是否存在全量数据权限
     */
    private static boolean isAllScope(Set<DataPermissionCurrentUser.CurrentUserRole> roles) {
        boolean allScope = false;
        for (DataPermissionCurrentUser.CurrentUserRole role : roles) {
            if (role == null) {
                throw new IllegalStateException("Data permission role must not be null");
            }
            DataScope dataScope = role.getDataScope();
            if (dataScope == null) {
                throw new IllegalArgumentException("暂不支持 [null] 数据权限");
            }
            allScope = allScope || DataScope.ALL.equals(dataScope);
        }
        return allScope;
    }

    /**
     * 将角色数据权限条件合并应用到查询条件
     *
     * @param queryWrapper   查询条件封装对象
     * @param dataPermission 数据权限注解
     * @param currentUser    当前用户信息
     */
    private void applyCondition(QueryWrapper queryWrapper, DataPermission dataPermission,
        DataPermissionCurrentUser currentUser) {
        QueryCondition combined = buildCombinedCondition(dataPermission, currentUser,
            currentUser.getRoles());
        if (combined == null) {
            return;
        }
        QueryCondition wrappedPermission = new Brackets(combined);
        QueryCondition existingWhere = CPI.getWhereQueryCondition(queryWrapper);
        QueryCondition whereCondition = existingWhere != null && existingWhere.checkEffective()
            ? new Brackets(existingWhere).and(wrappedPermission)
            : wrappedPermission;
        CPI.setWhereQueryCondition(queryWrapper, whereCondition);
        CPI.putContext(queryWrapper, DATA_PERMISSION_APPLIED_KEY, Boolean.TRUE);
    }

    /**
     * 根据当前用户角色构建合并后的数据权限条件
     *
     * @param dataPermission 数据权限注解
     * @param currentUser    当前用户信息
     * @param roles          当前用户角色集合
     * @return 合并后的查询条件，无可用角色时返回 null
     */
    private QueryCondition buildCombinedCondition(DataPermission dataPermission,
        DataPermissionCurrentUser currentUser,
        Set<DataPermissionCurrentUser.CurrentUserRole> roles) {
        QueryCondition combined = null;
        Set<DataScope> appliedScopes = EnumSet.noneOf(DataScope.class);
        for (DataPermissionCurrentUser.CurrentUserRole role : roles) {
            DataScope dataScope = role.getDataScope();
            if (dataScope != DataScope.CUSTOM && !appliedScopes.add(dataScope)) {
                continue;
            }
            QueryCondition roleCondition = switch (dataScope) {
                case DEPT_AND_CHILD -> buildDeptAndChildCondition(dataPermission, currentUser);
                case DEPT -> buildDeptCondition(dataPermission, currentUser);
                case SELF -> buildSelfCondition(dataPermission, currentUser);
                case CUSTOM -> buildCustomCondition(dataPermission, role);
                default -> throw new IllegalArgumentException(
                    "暂不支持 [%s] 数据权限".formatted(dataScope));
            };
            combined = combined == null ? roleCondition : combined.or(roleCondition);
        }
        return combined;
    }

    /**
     * 构建自定义数据权限条件
     *
     * @param dataPermission 数据权限
     * @param role           当前用户角色
     * @return 自定义数据权限条件
     */
    private QueryCondition buildCustomCondition(DataPermission dataPermission,
        DataPermissionCurrentUser.CurrentUserRole role) {
        if (CharSequenceUtil.isBlank(role.getRoleId())) {
            throw new IllegalStateException(
                "Data permission roleId must not be blank for CUSTOM scope");
        }
        QueryWrapper subQueryWrapper = QueryWrapper.create()
            .select(new QueryColumn(dataPermission.deptId()))
            .from(dataPermission.roleDeptTableAlias())
            .where(identityColumn(null, dataPermission.roleId()).eq(role.getRoleId()));
        return buildColumn(dataPermission.tableAlias(), dataPermission.deptId())
            .in(subQueryWrapper);
    }

    /**
     * 构建仅本人数据权限条件
     *
     * @param dataPermission 数据权限
     * @param currentUser    当前用户
     * @return 仅本人数据权限条件
     */
    private QueryCondition buildSelfCondition(DataPermission dataPermission,
        DataPermissionCurrentUser currentUser) {
        if (CharSequenceUtil.isBlank(currentUser.getUserId())) {
            throw new IllegalStateException(
                "Data permission userId must not be blank for SELF scope");
        }
        return identityColumn(dataPermission.tableAlias(), dataPermission.userId())
            .eq(currentUser.getUserId());
    }

    /**
     * 构建本部门数据权限条件
     *
     * @param dataPermission 数据权限
     * @param currentUser    当前用户
     * @return 本部门数据权限条件
     */
    private QueryCondition buildDeptCondition(DataPermission dataPermission,
        DataPermissionCurrentUser currentUser) {
        if (CharSequenceUtil.isBlank(currentUser.getDeptId())) {
            throw new IllegalStateException(
                "Data permission deptId must not be blank for DEPT scope");
        }
        return identityColumn(dataPermission.tableAlias(), dataPermission.deptId())
            .eq(currentUser.getDeptId());
    }

    /**
     * 构建本部门及以下数据权限条件
     *
     * @param dataPermission 数据权限
     * @param currentUser    当前用户
     * @return 本部门及以下数据权限条件
     */
    private QueryCondition buildDeptAndChildCondition(DataPermission dataPermission,
        DataPermissionCurrentUser currentUser) {
        if (CharSequenceUtil.isBlank(currentUser.getDeptId())) {
            throw new IllegalStateException(
                "Data permission deptId must not be blank for DEPT_AND_CHILD scope");
        }
        QueryWrapper subQueryWrapper = QueryWrapper.create()
            .select(new QueryColumn(dataPermission.id()))
            .from(dataPermission.deptTableAlias());
        QueryCondition idCondition = identityColumn(null, dataPermission.id())
            .eq(currentUser.getDeptId());
        if (dbType == DbType.POSTGRE_SQL) {
            subQueryWrapper.where(idCondition
                .or("position(concat(',', ?, ',') in concat(',', ancestors, ',')) > 0",
                    currentUser.getDeptId()));
        } else {
            subQueryWrapper.where(idCondition
                .or("find_in_set(?, ancestors)", currentUser.getDeptId()));
        }
        return buildColumn(dataPermission.tableAlias(), dataPermission.deptId())
            .in(subQueryWrapper);
    }

    /**
     * 构建标识列，PostgreSQL 下转换为文本类型避免类型不匹配
     *
     * @param tableAlias 表别名
     * @param columnName 列名
     * @return 查询列
     */
    private QueryColumn identityColumn(String tableAlias, String columnName) {
        QueryColumn column = buildColumn(tableAlias, columnName);
        return dbType == DbType.POSTGRE_SQL ? column.cast("TEXT") : column;
    }

    /**
     * 构建查询列，表别名为空时省略表别名
     *
     * @param tableAlias 表别名
     * @param columnName 列名
     * @return 查询列
     */
    private static QueryColumn buildColumn(String tableAlias, String columnName) {
        if (CharSequenceUtil.isNotEmpty(tableAlias)) {
            return new QueryColumn(tableAlias, columnName);
        }
        return new QueryColumn(columnName);
    }

    /**
     * 校验数据权限方言是否支持指定数据库类型
     *
     * @param dbType 数据库类型，不能为空
     * @throws IllegalArgumentException 数据库类型为空或不受支持时抛出
     * @since 3.1.0
     */
    public static void checkDbType(DbType dbType) {
        if (dbType == null) {
            throw new IllegalArgumentException("Data permission dialect db type must not be null");
        }
        if (dbType != DbType.MYSQL && dbType != DbType.POSTGRE_SQL) {
            throw new IllegalArgumentException(
                "Data permission dialect does not support db type: " + dbType);
        }
    }

    /**
     * 解析数据库类型对应的关键字包装方式
     *
     * @param dbType 数据库类型
     * @return 关键字包装方式
     */
    private static KeywordWrap resolveKeywordWrap(DbType dbType) {
        checkDbType(dbType);
        if (dbType == DbType.POSTGRE_SQL) {
            return KeywordWrap.DOUBLE_QUOTATION;
        }
        return KeywordWrap.BACK_QUOTE;
    }

    /**
     * 解析数据库类型对应的分页处理器
     *
     * @param dbType 数据库类型
     * @return 分页处理器
     */
    private static LimitOffsetProcessor resolveLimitOffsetProcessor(DbType dbType) {
        checkDbType(dbType);
        if (dbType == DbType.POSTGRE_SQL) {
            return LimitOffsetProcessor.POSTGRESQL;
        }
        return LimitOffsetProcessor.MYSQL;
    }

}
