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

package top.continew.starter.data.service.impl;

import top.continew.starter.core.util.ClassUtils;
import top.continew.starter.core.util.validation.CheckUtils;
import top.continew.starter.data.base.BaseMapper;
import top.continew.starter.data.service.IService;

/**
 * 通用业务实现类
 *
 * @param <M> Mapper 接口
 * @param <T> 实体类型
 * @author hellokaton
 * @since 1.5.0
 */
public class ServiceImpl<M extends BaseMapper<T>, T>
    extends com.mybatisflex.spring.service.impl.ServiceImpl<M, T>
    implements IService<T> {

    protected final Class<?>[] typeArguments = ClassUtils.getTypeArguments(this.getClass());
    protected final Class<T> entityClass = currentModelClass();

    /**
     * 解析当前实例的实体泛型类型
     *
     * @return 实体类型
     */
    protected Class<T> currentModelClass() {
        CheckUtils.throwIf(this.typeArguments.length < 2, "无法解析类 [{}] 的实体泛型参数", this
            .getClass().getName());
        return (Class<T>) this.typeArguments[1];
    }

}
