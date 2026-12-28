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

package top.continew.starter.extension.datapermission.provider;

import top.continew.starter.extension.datapermission.model.UserData;

/**
 * 数据权限用户数据提供者
 *
 * @author Charles7c
 * @since 1.1.0
 */
public interface DataPermissionUserDataProvider {

    /**
     * 是否过滤
     *
     * <p>无 {@code @DataPermission} 注解的语句不会调用该方法。受保护查询在一次执行中可能调用多次
     * （分页计数校验与 SQL 改写各一次），实现应基于当前请求上下文返回稳定结果，不要在方法内修改
     * 状态。</p>
     *
     * @return true：过滤；false：不过滤
     */
    boolean isFilter();

    /**
     * 获取用户数据
     *
     * @return 用户数据
     */
    UserData getUserData();
}
