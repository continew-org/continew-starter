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

import cn.hutool.core.collection.CollUtil;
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

    public DataPermissionDialect(DataPermissionFilter dataPermissionFilter) {
        this(dataPermissionFilter, DbType.MYSQL);
    }

    /**
     * 构造指定数据库方言类型的数据权限处理器
     *
     * @param dataPermissionFilter 数据权限过滤器
     * @param dbType               数据库类型（为 {@code null} 时回退 {@link DbType#MYSQL}）
     * @since 3.1.0
     */
    public DataPermissionDialect(DataPermissionFilter dataPermissionFilter, DbType dbType) {
        super(resolveKeywordWrap(dbType), resolveLimitOffsetProcessor(dbType));
        this.dataPermissionFilter = dataPermissionFilter;
        this.dbType = dbType != null ? dbType : DbType.MYSQL;
    }

    @Override
    public String forSelectByQuery(QueryWrapper queryWrapper) {
        if (!dataPermissionFilter.isFilter() || Boolean.TRUE.equals(CPI
            .getContext(queryWrapper, DATA_PERMISSION_APPLIED_KEY))) {
            return super.forSelectByQuery(queryWrapper);
        }
        DataPermission dataPermission = DataPermissionAspect.currentDataPermission();
        if (dataPermission == null) {
            return super.forSelectByQuery(queryWrapper);
        }
        DataPermissionCurrentUser currentUser = dataPermissionFilter.getCurrentUser();
        Set<DataPermissionCurrentUser.CurrentUserRole> roles = currentUser != null
            ? currentUser.getRoles()
            : null;
        if (currentUser == null || CollUtil.isEmpty(roles)) {
            throw new IllegalStateException(
                "Data permission current user or roles must not be empty");
        }
        for (DataPermissionCurrentUser.CurrentUserRole role : roles) {
            if (role == null) {
                throw new IllegalStateException("Data permission role must not be null");
            }
            if (DataScope.ALL.equals(role.getDataScope())) {
                return super.forSelectByQuery(queryWrapper);
            }
        }
        QueryCondition combined = buildCombinedCondition(dataPermission, currentUser, roles);
        if (combined != null) {
            QueryCondition existingWhere = CPI.getWhereQueryCondition(queryWrapper);
            QueryCondition wrappedPermission = new Brackets(combined);
            if (existingWhere != null && existingWhere.checkEffective()) {
                CPI.setWhereQueryCondition(queryWrapper,
                    new Brackets(existingWhere).and(wrappedPermission));
            } else {
                CPI.setWhereQueryCondition(queryWrapper, wrappedPermission);
            }
            CPI.putContext(queryWrapper, DATA_PERMISSION_APPLIED_KEY, Boolean.TRUE);
        }
        return super.forSelectByQuery(queryWrapper);
    }

    private QueryCondition buildCombinedCondition(DataPermission dataPermission,
        DataPermissionCurrentUser currentUser,
        Set<DataPermissionCurrentUser.CurrentUserRole> roles) {
        QueryCondition combined = null;
        Set<DataScope> appliedNonCustomScopes = EnumSet.noneOf(DataScope.class);
        for (DataPermissionCurrentUser.CurrentUserRole role : roles) {
            DataScope dataScope = role.getDataScope();
            if (dataScope == null) {
                throw new IllegalArgumentException("暂不支持 [null] 数据权限");
            }
            if (dataScope != DataScope.CUSTOM && !appliedNonCustomScopes.add(dataScope)) {
                continue;
            }
            QueryCondition roleCondition = switch (dataScope) {
                case DEPT_AND_CHILD ->
                    this.buildDeptAndChildCondition(dataPermission, currentUser);
                case DEPT -> this.buildDeptCondition(dataPermission, currentUser);
                case SELF -> this.buildSelfCondition(dataPermission, currentUser);
                case CUSTOM -> this.buildCustomCondition(dataPermission, role);
                default ->
                    throw new IllegalArgumentException("暂不支持 [%s] 数据权限".formatted(dataScope));
            };
            combined = combined == null ? roleCondition : combined.or(roleCondition);
        }
        return combined;
    }

    /**
     * 构建自定义数据权限表达式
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
            .select(dataPermission.deptId())
            .from(dataPermission.roleDeptTableAlias())
            .where(new QueryColumn(dataPermission.roleId()).eq(role.getRoleId()));
        return buildColumn(dataPermission.tableAlias(), dataPermission.deptId())
            .in(subQueryWrapper);
    }

    /**
     * 构建仅本人数据权限表达式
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
        return buildColumn(dataPermission.tableAlias(), dataPermission.userId())
            .eq(currentUser.getUserId());
    }

    /**
     * 构建本部门数据权限表达式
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
        return buildColumn(dataPermission.tableAlias(), dataPermission.deptId())
            .eq(currentUser.getDeptId());
    }

    /**
     * 构建本部门及以下数据权限表达式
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
            .select(dataPermission.id())
            .from(dataPermission.deptTableAlias());
        QueryCondition idCondition = new QueryColumn(dataPermission.id())
            .eq(currentUser.getDeptId());
        if (DbType.POSTGRE_SQL.equals(this.dbType)) {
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

    private static QueryColumn buildColumn(String tableAlias, String columnName) {
        if (CharSequenceUtil.isNotEmpty(tableAlias)) {
            return new QueryColumn(tableAlias, columnName);
        }
        return new QueryColumn(columnName);
    }

    private static KeywordWrap resolveKeywordWrap(DbType dbType) {
        if (dbType == null || dbType == DbType.MYSQL) {
            return KeywordWrap.BACK_QUOTE;
        }
        if (dbType == DbType.POSTGRE_SQL) {
            return KeywordWrap.DOUBLE_QUOTATION;
        }
        throw new IllegalArgumentException("Data permission dialect does not support db type: "
            + dbType);
    }

    private static LimitOffsetProcessor resolveLimitOffsetProcessor(DbType dbType) {
        if (dbType == null || dbType == DbType.MYSQL) {
            return LimitOffsetProcessor.MYSQL;
        }
        if (dbType == DbType.POSTGRE_SQL) {
            return LimitOffsetProcessor.POSTGRESQL;
        }
        throw new IllegalArgumentException("Data permission dialect does not support db type: "
            + dbType);
    }

}
