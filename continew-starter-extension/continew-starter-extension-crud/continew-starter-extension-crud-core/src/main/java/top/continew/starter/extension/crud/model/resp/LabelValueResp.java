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

package top.continew.starter.extension.crud.model.resp;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serial;
import java.io.Serializable;

/**
 * 键值对响应参数
 *
 * @param <T> 值类型
 * @author Charles7c
 * @since 2.1.0
 */
@Schema(description = "键值对响应参数")
// 响应体仅经 Jackson 序列化为 JSON，value/extra 不保证实现 Serializable 但不会走 Java 原生序列化
@SuppressWarnings("java:S1948")
public class LabelValueResp<T> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 标签
     */
    @Schema(description = "标签", example = "男")
    private String label;

    /**
     * 值
     */
    @Schema(description = "值", example = "1")
    private T value;

    /**
     * 是否禁用
     */
    @Schema(description = "是否禁用", example = "false")
    private Boolean disabled;

    /**
     * 额外数据
     */
    @Schema(description = "额外数据")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Object extra;

    /**
     * 创建标签、值、禁用状态与额外数据均未设置的键值对响应参数
     *
     * <p>
     * 标签、值、禁用状态与额外数据保持未设置，供反序列化等场景使用。
     * </p>
     */
    public LabelValueResp() {
    }

    /**
     * 使用指定标签与值创建键值对响应参数
     *
     * @param label 标签
     * @param value 值
     */
    public LabelValueResp(String label, T value) {
        this.label = label;
        this.value = value;
    }

    /**
     * 使用指定标签、值与额外数据创建键值对响应参数
     *
     * @param label 标签
     * @param value 值
     * @param extra 额外数据
     */
    public LabelValueResp(String label, T value, Object extra) {
        this.label = label;
        this.value = value;
        this.extra = extra;
    }

    /**
     * 使用指定标签、值与禁用状态创建键值对响应参数
     *
     * @param label    标签
     * @param value    值
     * @param disabled 是否禁用
     */
    public LabelValueResp(String label, T value, Boolean disabled) {
        this.label = label;
        this.value = value;
        this.disabled = disabled;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public T getValue() {
        return value;
    }

    public void setValue(T value) {
        this.value = value;
    }

    public Boolean getDisabled() {
        return disabled;
    }

    public void setDisabled(Boolean disabled) {
        this.disabled = disabled;
    }

    public Object getExtra() {
        return extra;
    }

    public void setExtra(Object extra) {
        this.extra = extra;
    }
}
