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

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.collection.CollUtil;
import com.mybatisflex.core.paginate.Page;
import io.swagger.v3.oas.annotations.media.Schema;

import java.io.Serial;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 分页信息
 *
 * @param <L> 列表数据类型
 * @author Charles7c
 * @since 1.0.0
 */
@Schema(description = "分页信息")
public class PageResp<L> extends BasePageResp<L> {

    @Serial
    private static final long serialVersionUID = 1L;

    /**
     * 创建列表数据与总记录数均未设置的分页信息
     *
     * <p>
     * 列表数据与总记录数保持默认初始值，供反序列化等场景使用。
     * </p>
     */
    public PageResp() {
    }

    /**
     * 使用指定列表数据与总记录数创建分页信息
     *
     * @param list  列表数据
     * @param total 总记录数
     */
    public PageResp(final List<L> list, final long total) {
        super(list, total);
    }

    /**
     * 基于 MyBatis Plus 分页数据构建分页信息，并将源数据转换为指定类型数据
     *
     * @param page        MyBatis Plus 分页数据
     * @param targetClass 目标类型 Class 对象
     * @param <T>         源列表数据类型
     * @param <E>         目标列表数据类型
     * @return 分页信息
     */
    public static <T, E> PageResp<E> build(Page<T> page, Class<E> targetClass) {
        if (page == null) {
            return empty();
        }
        return new PageResp<>(BeanUtil.copyToList(page.getRecords(), targetClass),
            page.getTotalRow());
    }

    /**
     * 基于 MyBatis Plus 分页数据构建分页信息
     *
     * @param page MyBatis Plus 分页数据
     * @param <E>  列表数据类型
     * @return 分页信息
     */
    public static <E> PageResp<E> build(Page<E> page) {
        if (page == null) {
            return empty();
        }
        return new PageResp<>(page.getRecords(), page.getTotalRow());
    }

    /**
     * 基于列表数据构建分页信息
     *
     * @param page 页码
     * @param size 每页条数
     * @param list 列表数据
     * @param <E>  列表数据类型
     * @return 分页信息
     */
    public static <E> PageResp<E> build(int page, int size, List<E> list) {
        if (CollUtil.isEmpty(list)) {
            return empty();
        }
        PageResp<E> pageResp = new PageResp<>();
        pageResp.setTotal(list.size());
        // 对列表数据进行分页
        int fromIndex = (page - 1) * size;
        if (fromIndex >= list.size()) {
            pageResp.setList(new ArrayList<>(0));
        } else {
            int toIndex = Math.min(fromIndex + size, list.size());
            pageResp.setList(list.subList(fromIndex, toIndex));
        }
        return pageResp;
    }

    /**
     * 空分页信息
     *
     * @param <E> 列表数据类型
     * @return 分页信息
     */
    private static <E> PageResp<E> empty() {
        return new PageResp<>(Collections.emptyList(), 0L);
    }
}
