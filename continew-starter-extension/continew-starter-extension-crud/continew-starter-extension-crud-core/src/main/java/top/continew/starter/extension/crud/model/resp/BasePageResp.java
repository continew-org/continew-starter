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

import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 分页响应参数
 *
 * @param <T> 列表数据类型
 * @author Charles7c
 * @since 2.5.2
 */
@Schema(description = "分页响应参数")
// 分页响应仅经 Jackson 序列化为 JSON，泛型元素不保证实现 Serializable 但不会走 Java 原生序列化
@SuppressWarnings("java:S1948")
public class BasePageResp<T> implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 列表数据
     */
    @Schema(description = "列表数据")
    private List<T> list;

    /**
     * 总记录数
     */
    @Schema(description = "总记录数", example = "10")
    private long total;

    /**
     * 创建列表数据与总记录数均未设置的分页响应参数
     *
     * <p>
     * 列表数据与总记录数保持默认初始值，供反序列化等场景使用。
     * </p>
     */
    public BasePageResp() {
    }

    /**
     * 使用指定列表数据与总记录数创建分页响应参数
     *
     * @param list  列表数据
     * @param total 总记录数
     */
    public BasePageResp(final List<T> list, final long total) {
        this.list = list;
        this.total = total;
    }

    public List<T> getList() {
        return list;
    }

    public void setList(List<T> list) {
        this.list = list;
    }

    public long getTotal() {
        return total;
    }

    public void setTotal(long total) {
        this.total = total;
    }
}
