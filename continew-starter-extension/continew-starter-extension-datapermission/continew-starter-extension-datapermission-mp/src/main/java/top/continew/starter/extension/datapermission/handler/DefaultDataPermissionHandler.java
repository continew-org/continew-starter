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

import cn.hutool.extra.spring.SpringUtil;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.StringUtils;
import com.baomidou.mybatisplus.extension.plugins.handler.DataPermissionHandler;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.expression.Function;
import net.sf.jsqlparser.expression.LongValue;
import net.sf.jsqlparser.expression.StringValue;
import net.sf.jsqlparser.expression.operators.conditional.AndExpression;
import net.sf.jsqlparser.expression.operators.conditional.OrExpression;
import net.sf.jsqlparser.expression.operators.relational.EqualsTo;
import net.sf.jsqlparser.expression.operators.relational.ExpressionList;
import net.sf.jsqlparser.expression.operators.relational.InExpression;
import net.sf.jsqlparser.expression.operators.relational.LikeExpression;
import net.sf.jsqlparser.expression.operators.relational.ParenthesedExpressionList;
import net.sf.jsqlparser.schema.Column;
import net.sf.jsqlparser.schema.Table;
import net.sf.jsqlparser.statement.select.ParenthesedSelect;
import net.sf.jsqlparser.statement.select.PlainSelect;
import net.sf.jsqlparser.statement.select.SelectItem;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.DeleteProvider;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.InsertProvider;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.SelectProvider;
import org.apache.ibatis.annotations.Update;
import org.apache.ibatis.annotations.UpdateProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import top.continew.starter.core.constant.StringConstants;
import top.continew.starter.data.enums.DatabaseType;
import top.continew.starter.data.util.MetaUtils;
import top.continew.starter.extension.datapermission.annotation.DataPermission;
import top.continew.starter.extension.datapermission.constant.DataPermissionConstants;
import top.continew.starter.extension.datapermission.enums.DataScope;
import top.continew.starter.extension.datapermission.exception.DataPermissionException;
import top.continew.starter.extension.datapermission.model.RoleData;
import top.continew.starter.extension.datapermission.model.UserData;
import top.continew.starter.extension.datapermission.provider.DataPermissionUserDataProvider;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.sql.DataSource;

/**
 * 默认数据权限处理器
 *
 * @author <a href="https://gitee.com/baomidou/mybatis-plus/issues/I37I90">DataPermissionInterceptor 如何使用？</a>
 * @author Charles7c
 * @since 1.1.0
 */
public class DefaultDataPermissionHandler implements DataPermissionHandler {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(DefaultDataPermissionHandler.class);
    private final DataPermissionUserDataProvider dataPermissionUserDataProvider;
    /**
     * Mapper类中所有方法数据权限注解缓存
     */
    private final Map<String, Map<String, MethodResolution>> annotationCache =
        new ConcurrentHashMap<>();

    public DefaultDataPermissionHandler(
        DataPermissionUserDataProvider dataPermissionUserDataProvider) {
        this.dataPermissionUserDataProvider = dataPermissionUserDataProvider;
    }

    @Override
    public Expression getSqlSegment(Expression where, String mappedStatementId) {
        try {
            MethodResolution resolution = findDataPermissionAnnotation(mappedStatementId);
            if (resolution == null || (resolution.annotation() == null
                && resolution.conflictReason() == null)) {
                return where;
            }
            if (!dataPermissionUserDataProvider.isFilter()) {
                return where;
            }
            if (resolution.conflictReason() != null) {
                throw conflictingAnnotations(mappedStatementId, resolution.conflictReason());
            }
            return buildDataScopeFilter(resolution.annotation(), where);
        } catch (Exception e) {
            if (e instanceof DataPermissionException dataPermissionException) {
                throw dataPermissionException;
            }
            LOGGER.error("Data permission handler build data scope filter occurred an error: {}.",
                e.getMessage(), e);
            throw new DataPermissionException(
                "Failed to build data permission filter for: " + mappedStatementId, e);
        }
    }

    /**
     * 判断指定 Mapper 方法在当前上下文是否需要进行数据权限过滤
     *
     * @param mappedStatementId Mapper 方法 ID
     * @return true：需要过滤；false：无需过滤
     */
    boolean isFilterRequired(String mappedStatementId) {
        MethodResolution resolution = findDataPermissionAnnotation(mappedStatementId);
        if (resolution == null || (resolution.annotation() == null
            && resolution.conflictReason() == null)) {
            return false;
        }
        if (!dataPermissionUserDataProvider.isFilter()) {
            return false;
        }
        if (resolution.conflictReason() != null) {
            throw conflictingAnnotations(mappedStatementId, resolution.conflictReason());
        }
        return true;
    }

    /**
     * 查找数据权限注解
     *
     * @param mappedStatementId Mapper 方法 ID
     * @return 方法解析结果，Mapper 中不存在同名方法时返回 null
     */
    private MethodResolution findDataPermissionAnnotation(String mappedStatementId) {
        int lastDotIndex = mappedStatementId.lastIndexOf(StringConstants.DOT);
        if (lastDotIndex == -1) {
            return null;
        }

        String className = mappedStatementId.substring(0, lastDotIndex);
        String methodName = mappedStatementId.substring(lastDotIndex + 1);
        Map<String, MethodResolution> methodResolutions = annotationCache
            .computeIfAbsent(className, key -> this.resolveMapperMethods(key, mappedStatementId));
        return methodResolutions.get(methodName);
    }

    /**
     * 解析 Mapper 全部方法的注解，结果按方法名索引
     *
     * @param className         Mapper 类名
     * @param mappedStatementId 触发解析的 Mapper 方法 ID，用于类加载失败的诊断
     * @return 以方法名为键的解析结果
     */
    private Map<String, MethodResolution> resolveMapperMethods(String className,
        String mappedStatementId) {
        Class<?> mapperClass;
        try {
            mapperClass = Class.forName(className);
        } catch (ClassNotFoundException e) {
            throw DataPermissionException.methodNotFound(mappedStatementId);
        }
        Map<String, List<Method>> methodsByName = new HashMap<>();
        this.collectMapperMethods(mapperClass, methodsByName, new LinkedHashSet<>());
        Map<String, MethodResolution> result = new HashMap<>();
        methodsByName
            .forEach((methodName, methods) -> result.put(methodName, resolveMethod(methods)));
        return Map.copyOf(result);
    }

    /**
     * 解析同名方法的注解
     *
     * <p>statement ID 无法区分重载与签名，不同参数签名必须解析出相同注解，带注解与未带注解
     * 混用视为冲突。同一签名以最具体的声明为准：覆盖方法未重复注解时按未保护处理，与
     * MyBatis 实际调用的方法声明一致。</p>
     *
     * @param methods 同一方法名的候选声明
     * @return 解析结果
     */
    private static MethodResolution resolveMethod(List<Method> methods) {
        List<String> details = new ArrayList<>();
        Set<DataPermission> resolvedAnnotations = new LinkedHashSet<>();
        boolean hasUnannotated = false;
        boolean conflict = false;
        for (Map.Entry<String, List<Method>> entry : groupBySignature(methods).entrySet()) {
            SignatureResolution resolution = resolveSignature(entry.getKey(), entry.getValue());
            details.add(resolution.detail());
            conflict = conflict || resolution.conflict();
            hasUnannotated = hasUnannotated || resolution.unannotated();
            resolvedAnnotations.addAll(resolution.declaredAnnotations());
        }
        if (conflict || resolvedAnnotations.size() > 1
            || (hasUnannotated && !resolvedAnnotations.isEmpty())) {
            return MethodResolution.conflict(details.toString());
        }
        return resolvedAnnotations.isEmpty()
            ? MethodResolution.unannotated()
            : MethodResolution.annotated(resolvedAnnotations.iterator().next());
    }

    /**
     * 按签名分组，保证解析顺序与反射返回顺序无关
     *
     * @param methods 同一方法名的候选声明
     * @return 以签名排序的声明分组
     */
    private static Map<String, List<Method>> groupBySignature(List<Method> methods) {
        Map<String, List<Method>> declarationsBySignature = new LinkedHashMap<>();
        methods.stream()
            .sorted(Comparator.comparing(DefaultDataPermissionHandler::signature))
            .forEach(method -> declarationsBySignature
                .computeIfAbsent(signature(method), key -> new ArrayList<>())
                .add(method));
        return declarationsBySignature;
    }

    /**
     * 解析同一签名下的声明：以最具体的声明为准，全部声明注解不一致视为冲突
     *
     * @param signature 方法签名
     * @param methods   同一签名的候选声明
     * @return 签名解析结果
     */
    private static SignatureResolution resolveSignature(String signature, List<Method> methods) {
        Set<DataPermission> groupAnnotations = new LinkedHashSet<>();
        for (Method method : methods) {
            DataPermission annotation = method.getAnnotation(DataPermission.class);
            if (annotation != null) {
                groupAnnotations.add(annotation);
            }
        }
        Set<DataPermission> declaredAnnotations = new LinkedHashSet<>();
        boolean unannotatedDeclaration = false;
        for (Method method : mostSpecific(methods)) {
            DataPermission annotation = method.getAnnotation(DataPermission.class);
            if (annotation == null) {
                unannotatedDeclaration = true;
            } else {
                declaredAnnotations.add(annotation);
            }
        }
        boolean conflict = groupAnnotations.size() > 1 || declaredAnnotations.size() > 1
            || (unannotatedDeclaration && !declaredAnnotations.isEmpty());
        String detail = signature + "=" + describe(groupAnnotations, unannotatedDeclaration);
        return new SignatureResolution(detail,
            declaredAnnotations,
            declaredAnnotations.isEmpty(),
            conflict);
    }

    /**
     * 收集可被 MyBatis 映射为 statement 的方法声明
     *
     * <p>{@code com.baomidou.mybatisplus.core.mapper.BaseMapper} 自身的方法声明不参与解析：其同名重载
     * 共用同一个 statement ID，且大量未注解重载无法逐一标注。业务接口重写并标注其中任一方法时，
     * 注解已覆盖该同名 statement，继承的其余重载不应触发冲突；业务自定义接口中的同名重载仍按规则
     * 校验。</p>
     *
     * @param type    当前类型
     * @param target  方法名与候选声明的映射
     * @param visited 已处理的类型
     */
    private void collectMapperMethods(Class<?> type,
        Map<String, List<Method>> target,
        Set<Class<?>> visited) {
        if (type == null || type == Object.class || type == BaseMapper.class
            || !visited.add(type)) {
            return;
        }
        for (Method method : type.getDeclaredMethods()) {
            if (isMapperMethod(method)) {
                target.computeIfAbsent(method.getName(), name -> new ArrayList<>()).add(method);
            }
        }
        this.collectMapperMethods(type.getSuperclass(), target, visited);
        for (Class<?> interfaceType : type.getInterfaces()) {
            this.collectMapperMethods(interfaceType, target, visited);
        }
    }

    /**
     * 判断方法是否可能被 MyBatis 映射：默认方法、桥接方法、合成方法及私有方法不会生成
     * statement。
     *
     * <p>public static 方法会在携带 MyBatis statement 注解（如 {@code @Select}）时由注解构建器
     * 注册为 statement，因此参与解析；未携带 statement 注解的静态方法仅为接口辅助方法。</p>
     *
     * @param method 方法声明
     * @return true：参与映射；false：忽略
     */
    private static boolean isMapperMethod(Method method) {
        int modifiers = method.getModifiers();
        if (!Modifier.isPublic(modifiers) || method.isDefault() || method.isBridge()
            || method.isSynthetic()) {
            return false;
        }
        return !Modifier.isStatic(modifiers) || hasStatementAnnotation(method);
    }

    /**
     * 判断方法是否声明了 MyBatis statement 注解
     *
     * @param method 方法声明
     * @return true：注解构建器会为其注册 statement
     */
    private static boolean hasStatementAnnotation(Method method) {
        return method.isAnnotationPresent(Select.class)
            || method.isAnnotationPresent(Update.class)
            || method.isAnnotationPresent(Insert.class)
            || method.isAnnotationPresent(Delete.class)
            || method.isAnnotationPresent(SelectProvider.class)
            || method.isAnnotationPresent(UpdateProvider.class)
            || method.isAnnotationPresent(InsertProvider.class)
            || method.isAnnotationPresent(DeleteProvider.class);
    }

    /**
     * 保留同一签名中最具体的声明，关联接口的重复声明全部保留。
     *
     * @param methods 同一签名的声明
     * @return 最具体的声明
     */
    private static List<Method> mostSpecific(List<Method> methods) {
        return methods.stream()
            .filter(method -> methods.stream()
                .noneMatch(other -> other != method
                    && method.getDeclaringClass() != other.getDeclaringClass()
                    && method.getDeclaringClass().isAssignableFrom(other.getDeclaringClass())))
            .toList();
    }

    /**
     * 生成方法签名描述
     *
     * @param method 方法声明
     * @return 方法名与参数类型
     */
    private static String signature(Method method) {
        return method.getName() + Arrays.toString(method.getParameterTypes());
    }

    /**
     * 描述声明解析结果，用于冲突诊断
     *
     * @param annotations   注解集合
     * @param unannotated   是否存在未注解声明
     * @return 解析结果描述
     */
    private static String describe(Set<DataPermission> annotations, boolean unannotated) {
        if (annotations.isEmpty()) {
            return "unannotated";
        }
        String described = String
            .join(", ", annotations.stream().map(DefaultDataPermissionHandler::describe).sorted()
                .toList());
        return unannotated ? described + ", unannotated" : described;
    }

    /**
     * 描述数据权限注解配置，用于冲突诊断
     *
     * @param annotation 数据权限注解
     * @return 注解配置描述
     */
    private static String describe(DataPermission annotation) {
        return ("@DataPermission(tableAlias=\"%s\", id=\"%s\", deptId=\"%s\", userId=\"%s\", "
            + "roleId=\"%s\", deptTableAlias=\"%s\", roleDeptTableAlias=\"%s\")")
            .formatted(annotation.tableAlias(),
                annotation.id(),
                annotation.deptId(),
                annotation.userId(),
                annotation.roleId(),
                annotation.deptTableAlias(),
                annotation.roleDeptTableAlias());
    }

    /**
     * 构建数据范围过滤条件
     *
     * @param dataPermission 数据权限
     * @param where          当前查询条件
     * @return 构建后查询条件
     */
    private Expression buildDataScopeFilter(DataPermission dataPermission, Expression where) {
        UserData userData = dataPermissionUserDataProvider.getUserData();
        if (userData == null) {
            throw DataPermissionException.invalidUserData("User data is null");
        }
        if (!userData.isValid()) {
            throw DataPermissionException.invalidUserData(
                "User data requires a non-null userId, a non-null deptId and at least one role");
        }

        List<RoleData> roles = this.validateRoles(userData.getRoles());
        // ALL 不构造过滤条件，但查询仍受租户插件约束
        if (roles.stream().anyMatch(role -> DataScope.ALL.equals(role.getDataScope()))) {
            return where;
        }

        Expression expression = null;
        for (RoleData roleData : roles) {
            DataScope dataScope = roleData.getDataScope();
            expression = switch (dataScope) {
                case DEPT_AND_CHILD ->
                    buildDeptAndChildExpression(dataPermission, userData, expression);
                case DEPT -> buildDeptExpression(dataPermission, userData, expression);
                case SELF -> buildSelfExpression(dataPermission, userData, expression);
                case CUSTOM -> buildCustomExpression(dataPermission, roleData, expression);
                default -> throw DataPermissionException.unsupportedDataScope(dataScope.toString());
            };
        }

        return where != null ? new AndExpression(where, new ParenthesedExpressionList<>(expression))
            : expression;
    }

    /**
     * 校验并整理角色数据
     *
     * <p>所有非法角色都在构造条件前统一拒绝，避免 ALL 角色与非法角色的遍历顺序影响最终结果。</p>
     *
     * @param roles 角色数据集合
     * @return 已校验的角色列表
     */
    private List<RoleData> validateRoles(Set<RoleData> roles) {
        List<RoleData> validatedRoles = new ArrayList<>(roles.size());
        for (RoleData roleData : roles) {
            if (roleData == null) {
                throw DataPermissionException.invalidUserData("Role data is null");
            }
            DataScope dataScope = roleData.getDataScope();
            if (dataScope == null) {
                throw DataPermissionException.invalidUserData(
                    "Role " + roleData.getRoleId() + " has no data scope");
            }
            if (DataScope.CUSTOM.equals(dataScope) && roleData.getRoleId() == null) {
                throw DataPermissionException.invalidUserData(
                    "CUSTOM data scope requires a non-null role id");
            }
            validatedRoles.add(roleData);
        }
        return validatedRoles;
    }

    /**
     * 构建本部门及以下数据权限表达式
     *
     * <p>
     * 处理完后的 SQL 示例：<br /> select t1.* from table as t1 where t1.dept_id in (select id from sys_dept where id = xxx or
     * find_in_set(xxx, ancestors));
     * </p>
     *
     * @param dataPermission 数据权限
     * @param userData       用户数据
     * @param expression     处理前的表达式
     * @return 处理完后的表达式
     */
    private Expression buildDeptAndChildExpression(DataPermission dataPermission,
        UserData userData,
        Expression expression) {
        ParenthesedSelect subSelect = new ParenthesedSelect();
        PlainSelect select = new PlainSelect();
        select.setSelectItems(
            Collections.singletonList(new SelectItem<>(new Column(dataPermission.id()))));
        select.setFromItem(new Table(dataPermission.deptTableAlias()));

        EqualsTo equalsTo = new EqualsTo();
        equalsTo.setLeftExpression(new Column(dataPermission.id()));
        equalsTo.setRightExpression(new LongValue(userData.getDeptId()));

        DatabaseType databaseType = MetaUtils.getDatabaseType(SpringUtil.getBean(DataSource.class));
        Expression inSetExpression;
        if (DatabaseType.MYSQL.getDatabase().equalsIgnoreCase(databaseType.getDatabase())) {
            Function findInSetFunction = new Function();
            findInSetFunction.setName("find_in_set");
            findInSetFunction.setParameters(new ExpressionList(new LongValue(userData
                .getDeptId()), new Column(DataPermissionConstants.ANCESTORS_COLUMN)));
            inSetExpression = findInSetFunction;
        } else if (DatabaseType.POSTGRE_SQL.getDatabase()
            .equalsIgnoreCase(databaseType.getDatabase())) {
            // 构建 concat 函数
            Function concatFunction = new Function("concat");
            concatFunction
                .setParameters(
                    new ExpressionList<>(new Column(DataPermissionConstants.ANCESTORS_COLUMN),
                        new StringValue(",")));

            // 创建 LIKE 函数
            LikeExpression likeExpression = new LikeExpression();
            likeExpression.setLeftExpression(concatFunction);
            likeExpression.setRightExpression(new StringValue("%," + userData.getDeptId() + ",%"));
            inSetExpression = likeExpression;
        } else {
            throw DataPermissionException.unsupportedDatabase(databaseType.getDatabase());
        }

        select.setWhere(new OrExpression(equalsTo, inSetExpression));
        subSelect.setSelect(select);
        // 构建父查询
        InExpression inExpression = new InExpression();
        inExpression.setLeftExpression(
            this.buildColumn(dataPermission.tableAlias(), dataPermission.deptId()));
        inExpression.setRightExpression(subSelect);
        return expression != null ? new OrExpression(expression, inExpression) : inExpression;
    }

    /**
     * 构建本部门数据权限表达式
     *
     * <p>
     * 处理完后的 SQL 示例：<br /> select t1.* from table as t1 where t1.dept_id = xxx;
     * </p>
     *
     * @param dataPermission 数据权限
     * @param userData       用户数据
     * @param expression     处理前的表达式
     * @return 处理完后的表达式
     */
    private Expression buildDeptExpression(DataPermission dataPermission, UserData userData,
        Expression expression) {
        EqualsTo equalsTo = new EqualsTo();
        equalsTo.setLeftExpression(
            this.buildColumn(dataPermission.tableAlias(), dataPermission.deptId()));
        equalsTo.setRightExpression(new LongValue(userData.getDeptId()));
        return expression != null ? new OrExpression(expression, equalsTo) : equalsTo;
    }

    /**
     * 构建仅本人数据权限表达式
     *
     * <p>
     * 处理完后的 SQL 示例：<br /> select t1.* from table as t1 where t1.create_user = xxx;
     * </p>
     *
     * @param dataPermission 数据权限
     * @param userData       用户数据
     * @param expression     处理前的表达式
     * @return 处理完后的表达式
     */
    private Expression buildSelfExpression(DataPermission dataPermission, UserData userData,
        Expression expression) {
        EqualsTo equalsTo = new EqualsTo();
        equalsTo.setLeftExpression(
            this.buildColumn(dataPermission.tableAlias(), dataPermission.userId()));
        equalsTo.setRightExpression(new LongValue(userData.getUserId()));
        return expression != null ? new OrExpression(expression, equalsTo) : equalsTo;
    }

    /**
     * 构建自定义数据权限表达式
     *
     * <p>
     * 处理完后的 SQL 示例：<br /> select t1.* from table as t1 where t1.dept_id in (select dept_id from sys_role_dept where
     * role_id = xxx);
     * </p>
     *
     * @param dataPermission 数据权限
     * @param roleData       角色上下文
     * @param expression     处理前的表达式
     * @return 处理完后的表达式
     */
    private Expression buildCustomExpression(DataPermission dataPermission, RoleData roleData,
        Expression expression) {
        ParenthesedSelect subSelect = new ParenthesedSelect();
        PlainSelect select = new PlainSelect();
        select.setSelectItems(
            Collections.singletonList(new SelectItem<>(new Column(dataPermission.deptId()))));
        select.setFromItem(new Table(dataPermission.roleDeptTableAlias()));
        EqualsTo equalsTo = new EqualsTo();
        equalsTo.setLeftExpression(new Column(dataPermission.roleId()));
        equalsTo.setRightExpression(new LongValue(roleData.getRoleId()));
        select.setWhere(equalsTo);
        subSelect.setSelect(select);
        // 构建父查询
        InExpression inExpression = new InExpression();
        inExpression.setLeftExpression(
            this.buildColumn(dataPermission.tableAlias(), dataPermission.deptId()));
        inExpression.setRightExpression(subSelect);
        return expression != null ? new OrExpression(expression, inExpression) : inExpression;
    }

    /**
     * 构建 Column
     *
     * @param tableAlias 表别名
     * @param columnName 字段名称
     * @return 带表别名字段
     */
    private Column buildColumn(String tableAlias, String columnName) {
        if (StringUtils.isNotEmpty(tableAlias)) {
            return new Column("%s.%s".formatted(tableAlias, columnName));
        }
        return new Column(columnName);
    }

    /**
     * 构造注解冲突异常
     *
     * @param mappedStatementId Mapper 方法 ID
     * @param detail            冲突声明描述
     * @return 数据权限异常
     */
    private static DataPermissionException conflictingAnnotations(String mappedStatementId,
        String detail) {
        return new DataPermissionException("Conflicting @DataPermission for '" + mappedStatementId
            + "': " + detail
            + ". MyBatis statement IDs only contain the mapper class and method name, so overloads "
            + "and overrides cannot define different data permission rules; keep them identical or "
            + "rename the methods");
    }

    /**
     * 同一方法签名的注解解析结果
     *
     * @param detail              签名解析描述，用于冲突诊断
     * @param declaredAnnotations 最具体声明携带的注解
     * @param unannotated         最具体声明未携带注解
     * @param conflict            签名内存在不一致声明
     */
    private record SignatureResolution(String detail,
        Set<DataPermission> declaredAnnotations,
        boolean unannotated,
        boolean conflict) {
    }

    /**
     * Mapper 方法数据权限解析结果
     *
     * @param annotation     解析出的注解，未注解或冲突时为 null
     * @param conflictReason 冲突诊断，非冲突时为 null
     */
    private record MethodResolution(DataPermission annotation, String conflictReason) {

        /**
         * 注解一致的解析结果
         *
         * @param annotation 数据权限注解
         * @return 解析结果
         */
        static MethodResolution annotated(DataPermission annotation) {
            return new MethodResolution(annotation, null);
        }

        /**
         * 未声明数据权限注解的解析结果
         *
         * @return 解析结果
         */
        static MethodResolution unannotated() {
            return new MethodResolution(null, null);
        }

        /**
         * 注解冲突的解析结果
         *
         * @param conflictReason 冲突诊断
         * @return 解析结果
         */
        static MethodResolution conflict(String conflictReason) {
            return new MethodResolution(null, conflictReason);
        }
    }
}
