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
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Sort;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import top.continew.starter.core.exception.BadRequestException;
import top.continew.starter.data.annotation.Query;
import top.continew.starter.data.enums.QueryType;

import jakarta.validation.Validator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * MyBatis Plus {@link QueryWrapperHelper} 离线单元测试
 *
 * @author luoqiz
 * @since 3.1.0
 */
@SpringJUnitConfig(QueryWrapperHelperTest.ValidatorConfig.class)
class QueryWrapperHelperTest {

    @Configuration(proxyBeanMethods = false)
    @Import(SpringUtil.class)
    static class ValidatorConfig {

        @Bean
        Validator jakartaValidator() {
            return mock(Validator.class);
        }
    }

    @Test
    void shouldApplySortWhenQueryIsNull() {
        QueryWrapper<Object> wrapper = QueryWrapperHelper.build(null,
            Sort.by(Sort.Order.desc("createTime")));
        assertThat(wrapper.getSqlSegment()).contains("ORDER BY create_time DESC");
    }

    @Test
    void shouldSupportPrimitiveArraySetAndNullContainingArray() {
        ArrayAndSetQuery query = new ArrayAndSetQuery();
        query.ids = new int[] {1, 2, 3};
        query.range = new LinkedHashSet<>(List.of(10, 20));
        query.names = new String[] {"alice", null};

        QueryWrapper<Object> wrapper = QueryWrapperHelper.build(query);
        String sqlSegment = wrapper.getSqlSegment();
        assertThat(sqlSegment).contains("id IN").contains("score BETWEEN").contains("name IN");
        assertThat(wrapper.getParamNameValuePairs().values()).contains(1, 2, 3, 10, 20, "alice");
    }

    @Test
    void shouldRejectInvalidBetweenAndInTypesInsteadOfSwallowing() {
        InvalidBetweenQuery invalidRange = new InvalidBetweenQuery();
        invalidRange.range = "not-a-list";
        assertThatThrownBy(() -> QueryWrapperHelper.build(invalidRange))
            .isInstanceOf(BadRequestException.class);

        NullEndpointBetweenQuery nullEndpoint = new NullEndpointBetweenQuery();
        nullEndpoint.range = new Integer[] {1, null};
        assertThatThrownBy(() -> QueryWrapperHelper.build(nullEndpoint))
            .isInstanceOf(BadRequestException.class);
    }

    @Test
    void shouldSkipIsNullAndIsNotNullWhenBooleanFalse() {
        NullFlagQuery falseQuery = new NullFlagQuery();
        falseQuery.deletedAt = Boolean.FALSE;
        falseQuery.publishedAt = Boolean.FALSE;
        assertThat(QueryWrapperHelper.build(falseQuery).getSqlSegment()).isEmpty();

        NullFlagQuery trueQuery = new NullFlagQuery();
        trueQuery.deletedAt = Boolean.TRUE;
        trueQuery.publishedAt = Boolean.TRUE;
        assertThat(QueryWrapperHelper.build(trueQuery).getSqlSegment())
            .contains("deleted_at IS NULL")
            .contains("published_at IS NOT NULL");
    }

    private static final class ArrayAndSetQuery {

        @Query(type = QueryType.IN, columns = {"id"})
        private int[] ids;

        @Query(type = QueryType.BETWEEN, columns = {"score"})
        private Set<Integer> range;

        @Query(type = QueryType.IN, columns = {"name"})
        private String[] names;
    }

    private static final class InvalidBetweenQuery {

        @Query(type = QueryType.BETWEEN, columns = {"score"})
        private String range;
    }

    private static final class NullEndpointBetweenQuery {

        @Query(type = QueryType.BETWEEN, columns = {"score"})
        private Integer[] range;
    }

    private static final class NullFlagQuery {

        @Query(type = QueryType.IS_NULL)
        private Boolean deletedAt;

        @Query(type = QueryType.IS_NOT_NULL)
        private Boolean publishedAt;
    }
}
