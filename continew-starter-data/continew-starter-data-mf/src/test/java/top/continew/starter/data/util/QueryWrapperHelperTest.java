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

package top.continew.starter.data.util;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import cn.hutool.extra.spring.SpringUtil;
import com.mybatisflex.core.query.QueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import top.continew.starter.core.exception.BadRequestException;
import top.continew.starter.data.annotation.Query;
import top.continew.starter.data.enums.LogicalRelation;
import top.continew.starter.data.enums.QueryType;

import jakarta.validation.Validator;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;

/**
 * MyBatis Flex {@link QueryWrapperHelper} 离线单元测试。
 *
 * <p>直接对公开入口 {@code build} 产出的 QueryWrapper 渲染 SQL，断言多列条件的 OR/AND
 * 组合语义、各类查询条件与排序校验，无需数据库即可锁定查询条件构建契约。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@SpringJUnitConfig(QueryWrapperHelperTest.ValidatorConfig.class)
class QueryWrapperHelperTest {

    private static final String USER_LIKE = "username LIKE '%一号%'";
    private static final String NICKNAME_LIKE = "nickname LIKE '%一号%'";
    private static final String OR_CLAUSE = " OR ";

    /**
     * 仅为单元测试提供校验器实现与 Hutool Spring 上下文的最小配置。
     */
    @Configuration(proxyBeanMethods = false)
    @Import(SpringUtil.class)
    static class ValidatorConfig {

        /**
         * 提供占位校验器 Bean，满足 {@code Validator} 静态初始化的依赖要求。
         *
         * @return 校验器占位实现
         */
        @Bean
        Validator jakartaValidator() {
            return mock(Validator.class);
        }
    }

    /**
     * 多列未显式声明逻辑关系时默认 OR：两列条件以 OR 连接，且不出现跨列 AND。
     */
    @Test
    void shouldCombineMultipleColumnsWithOrByDefault() {
        KeywordQuery query = new KeywordQuery("一号");
        String sql = QueryWrapperHelper.build(query).toSQL();
        assertThat(sql).contains(USER_LIKE, NICKNAME_LIKE, OR_CLAUSE);
        assertThat(sql.replace(" ", "")).doesNotContain(")AND(username");
    }

    /**
     * 多列显式声明 AND：两列条件各自以 AND 连接，不出现 OR。
     */
    @Test
    void shouldCombineMultipleColumnsWithAndWhenDeclared() {
        AndKeywordQuery query = new AndKeywordQuery("一号");
        String sql = QueryWrapperHelper.build(query).toSQL();
        assertThat(sql).contains(USER_LIKE, NICKNAME_LIKE, " AND ").doesNotContain(OR_CLAUSE);
    }

    /**
     * 多列 OR 分组与其它字段条件结合时整体保持 AND，OR 仅作用于分组内的列条件。
     */
    @Test
    void shouldKeepOrGroupAndedWithOtherFields() {
        MixedQuery query = new MixedQuery(10L, "一号");
        String sql = QueryWrapperHelper.build(query).toSQL();
        assertThat(sql).contains("dept_id = 10", USER_LIKE, NICKNAME_LIKE, OR_CLAUSE);
        assertThat(sql.replace(" ", "")).contains("(dept_id=10)AND(");
    }

    /**
     * 单列条件仍按单列语义渲染，不受多列逻辑关系分支影响。
     */
    @Test
    void shouldKeepSingleColumnConditionUnchanged() {
        String sql = QueryWrapperHelper.build(new DeptQuery(10L)).toSQL();
        assertThat(sql).contains("dept_id = 10").doesNotContain(OR_CLAUSE).doesNotContain(" AND ");
    }

    /**
     * 查询为 null 时排序仍生效，空排序不生成排序，非法排序字段被拒绝。
     */
    @Test
    void shouldApplySortAndRejectIllegalSortProperty() {
        String sql = QueryWrapperHelper.build(null, Sort.by(Sort.Order.desc("updateTime")))
            .toSQL();
        assertThat(sql).contains("ORDER BY update_time DESC");
        assertThat(QueryWrapperHelper.build(new DeptQuery(10L), null).toSQL())
            .doesNotContain("ORDER BY");

        Sort prohibitedSort = Sort.by("information_schema");
        assertThatThrownBy(() -> QueryWrapperHelper.build(null, prohibitedSort))
            .isInstanceOf(BadRequestException.class).hasMessageContaining("排序字段");
        Sort malformedSort = Sort.by("bad prop");
        assertThatThrownBy(() -> QueryWrapperHelper.build(null, malformedSort))
            .isInstanceOf(BadRequestException.class).hasMessageContaining("无效的排序字段");
    }

    /**
     * 剩余查询类型均渲染为对应 SQL 片段。
     */
    @Test
    void shouldRenderRemainingQueryTypes() {
        String sql = QueryWrapperHelper.build(new RemainingTypeQuery()).toSQL();
        assertThat(sql).contains("ne_field != 2", "gt_field > 3", "ge_field >= 4",
            "lt_field < 5", "le_field <= 6", "like_left_field LIKE", "like_right_field LIKE",
            "in_field IN (1, 2)", "not_in_field NOT IN (3, 4)", "between_field BETWEEN",
            "is_null_field IS NULL", "is_not_null_field IS NOT NULL");
    }

    /**
     * 空字段列表或空查询返回原封装对象并保留已有条件与排序，null 封装对象抛出
     * IllegalArgumentException。
     */
    @Test
    void shouldRejectNullQueryWrapperAndPreserveExistingWrapper() {
        DeptQuery deptQuery = new DeptQuery(5L);
        List<Field> emptyFields = Collections.emptyList();
        QueryWrapper wrapper = QueryWrapper.create();
        wrapper.eq("existing_col", "v");
        wrapper.orderBy("existing_col", true);
        QueryWrapper result = QueryWrapperHelper.build(null, emptyFields, wrapper);
        assertThat(result).isSameAs(wrapper);
        assertThat(result.toSQL()).contains("existing_col = 'v'", "ORDER BY existing_col");
        assertThat(QueryWrapperHelper.build(deptQuery, emptyFields, wrapper)).isSameAs(wrapper);
        assertThatThrownBy(() -> QueryWrapperHelper.build(deptQuery, emptyFields, null))
            .isInstanceOf(IllegalArgumentException.class).hasMessage("queryWrapper 不能为空");
    }

    /**
     * 多列 OR 模糊查询条件对象（默认逻辑关系）。
     */
    private static class KeywordQuery {

        /**
         * 关键词（用户名或昵称任一命中）
         */
        @Query(type = QueryType.LIKE, columns = {"username", "nickname"})
        private final String keyword;

        /**
         * 构造关键词条件
         *
         * @param keyword 关键词
         */
        KeywordQuery(String keyword) {
            this.keyword = keyword;
        }
    }

    /**
     * 多列 AND 模糊查询条件对象。
     */
    private static class AndKeywordQuery {

        /**
         * 关键词（用户名与昵称须同时命中）
         */
        @Query(type = QueryType.LIKE, columns = {"username", "nickname"},
            logicalRelation = LogicalRelation.AND)
        private final String keyword;

        /**
         * 构造关键词条件
         *
         * @param keyword 关键词
         */
        AndKeywordQuery(String keyword) {
            this.keyword = keyword;
        }
    }

    /**
     * 等值字段与多列 OR 字段混合的条件对象。
     */
    private static class MixedQuery {

        /**
         * 部门等值查询
         */
        @Query(type = QueryType.EQ)
        private final Long deptId;

        /**
         * 关键词（用户名或昵称任一命中）
         */
        @Query(type = QueryType.LIKE, columns = {"username", "nickname"})
        private final String keyword;

        /**
         * 构造混合条件
         *
         * @param deptId  部门 ID
         * @param keyword 关键词
         */
        MixedQuery(Long deptId, String keyword) {
            this.deptId = deptId;
            this.keyword = keyword;
        }
    }

    private static final class RemainingTypeQuery {

        @Query(type = QueryType.NE)
        private Integer neField = 2;

        @Query(type = QueryType.GT)
        private Integer gtField = 3;

        @Query(type = QueryType.GE)
        private Integer geField = 4;

        @Query(type = QueryType.LT)
        private Integer ltField = 5;

        @Query(type = QueryType.LE)
        private Integer leField = 6;

        @Query(type = QueryType.LIKE_LEFT)
        private String likeLeftField = "l";

        @Query(type = QueryType.LIKE_RIGHT)
        private String likeRightField = "r";

        @Query(type = QueryType.IN)
        private List<Integer> inField = List.of(1, 2);

        @Query(type = QueryType.NOT_IN)
        private List<Integer> notInField = List.of(3, 4);

        @Query(type = QueryType.BETWEEN)
        private List<Integer> betweenField = List.of(1, 2);

        @Query(type = QueryType.IS_NULL)
        private Boolean isNullField = Boolean.TRUE;

        @Query(type = QueryType.IS_NOT_NULL)
        private Boolean isNotNullField = Boolean.TRUE;
    }

    /**
     * 单列等值查询条件对象。
     */
    private static class DeptQuery {

        /**
         * 部门等值查询
         */
        @Query(type = QueryType.EQ)
        private final Long deptId;

        /**
         * 构造部门条件
         *
         * @param deptId 部门 ID
         */
        DeptQuery(Long deptId) {
            this.deptId = deptId;
        }
    }
}
