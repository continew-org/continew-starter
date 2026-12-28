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

package top.continew.starter.extension.datapermission.mp.it.mapper;

import com.baomidou.mybatisplus.annotation.InterceptorIgnore;
import com.baomidou.mybatisplus.core.metadata.IPage;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import top.continew.starter.extension.datapermission.annotation.DataPermission;
import top.continew.starter.extension.datapermission.mp.it.entity.ItDpUser;

/**
 * 接口级忽略数据权限的测试 Mapper
 *
 * <p>{@code @InterceptorIgnore(dataPermission = "true")} 声明在接口上时，
 * {@code InterceptorIgnoreHelper} 按 Mapper 类名缓存忽略策略，接口内全部 statement 跳过
 * 数据权限改写与自定义 count 守卫。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@InterceptorIgnore(dataPermission = "true")
public interface ItDpIgnoredUserMapper {

    /**
     * 按数据权限注解分页查询用户列表，接口级忽略数据权限。
     *
     * @param page     分页参数
     * @param username 用户名模糊匹配条件
     * @return 未经数据权限改写的分页结果
     */
    @Select("SELECT * FROM dp_it_user WHERE username LIKE CONCAT('%', #{username}, '%')")
    @DataPermission(deptTableAlias = "dp_it_dept", roleDeptTableAlias = "dp_it_role_dept")
    IPage<ItDpUser> selectPermissionUsersByPage(IPage<ItDpUser> page,
        @Param("username") String username);

    /**
     * 自定义 count 语句（无数据权限注解）。
     *
     * @param username 用户名模糊匹配条件
     * @return 统计数
     */
    @Select("SELECT COUNT(*) FROM dp_it_user WHERE username LIKE CONCAT('%', #{username}, '%')")
    long countUsersByName(@Param("username") String username);
}
