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

import java.util.List;
import java.util.function.Consumer;

/**
 * 查询条件应用器
 *
 * <p>将解析校验后的查询条件写入具体 ORM 的查询条件封装对象，用于隔离 MyBatis Plus 与
 * MyBatis Flex 的 QueryWrapper API 差异。</p>
 *
 * @param <W> 查询条件封装对象类型
 * @author Charles7c
 * @since 3.1.0
 */
public interface QueryConditionApplier<W> {

    /**
     * 追加等于查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param value   字段值
     * @since 3.1.0
     */
    void eq(W wrapper, String column, Object value);

    /**
     * 追加不等于查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param value   字段值
     * @since 3.1.0
     */
    void ne(W wrapper, String column, Object value);

    /**
     * 追加大于查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param value   字段值
     * @since 3.1.0
     */
    void gt(W wrapper, String column, Object value);

    /**
     * 追加大于等于查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param value   字段值
     * @since 3.1.0
     */
    void ge(W wrapper, String column, Object value);

    /**
     * 追加小于查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param value   字段值
     * @since 3.1.0
     */
    void lt(W wrapper, String column, Object value);

    /**
     * 追加小于等于查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param value   字段值
     * @since 3.1.0
     */
    void le(W wrapper, String column, Object value);

    /**
     * 追加范围查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param start   起始值
     * @param end     结束值
     * @since 3.1.0
     */
    void between(W wrapper, String column, Object start, Object end);

    /**
     * 追加模糊查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param value   字段值
     * @since 3.1.0
     */
    void like(W wrapper, String column, Object value);

    /**
     * 追加左模糊查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param value   字段值
     * @since 3.1.0
     */
    void likeLeft(W wrapper, String column, Object value);

    /**
     * 追加右模糊查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param value   字段值
     * @since 3.1.0
     */
    void likeRight(W wrapper, String column, Object value);

    /**
     * 追加包含查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param values  值列表
     * @since 3.1.0
     */
    void in(W wrapper, String column, List<Object> values);

    /**
     * 追加不包含查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @param values  值列表
     * @since 3.1.0
     */
    void notIn(W wrapper, String column, List<Object> values);

    /**
     * 追加空值查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @since 3.1.0
     */
    void isNull(W wrapper, String column);

    /**
     * 追加非空查询条件
     *
     * @param wrapper 查询条件封装对象
     * @param column  列名
     * @since 3.1.0
     */
    void isNotNull(W wrapper, String column);

    /**
     * 以 AND 关系追加嵌套条件
     *
     * @param wrapper  查询条件封装对象
     * @param consumer 嵌套条件消费者
     * @since 3.1.0
     */
    void and(W wrapper, Consumer<W> consumer);

    /**
     * 以 OR 关系追加嵌套条件
     *
     * @param wrapper  查询条件封装对象
     * @param consumer 嵌套条件消费者
     * @since 3.1.0
     */
    void or(W wrapper, Consumer<W> consumer);

    /**
     * 追加排序条件
     *
     * @param wrapper       查询条件封装对象
     * @param column        排序列名
     * @param isAscending   是否升序
     * @since 3.1.0
     */
    void orderBy(W wrapper, String column, boolean isAscending);
}
