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

import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import top.continew.starter.extension.datapermission.annotation.DataPermission;
import top.continew.starter.extension.datapermission.mp.it.entity.ItDpUser;

import java.io.Serializable;
import java.util.Collection;

/**
 * 数据权限写操作测试 Mapper
 *
 * <p>按业务 Mapper 的方式重写并标注 {@code BaseMapper} 的写方法，验证数据范围条件被拼入真实
 * UPDATE/DELETE 语句并约束实际影响行数。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
public interface ItDpWriteMapper extends BaseMapper<ItDpUser> {

    /**
     * 按主键更新（带数据权限注解）。
     *
     * @param entity 实体
     * @return 影响行数
     */
    @DataPermission(deptTableAlias = "dp_it_dept", roleDeptTableAlias = "dp_it_role_dept")
    @Override
    int updateById(@Param("et") ItDpUser entity);

    /**
     * 按条件更新实体（带数据权限注解）。
     *
     * @param entity  实体
     * @param wrapper 更新条件
     * @return 影响行数
     */
    @DataPermission(deptTableAlias = "dp_it_dept", roleDeptTableAlias = "dp_it_role_dept")
    @Override
    int update(@Param("et") ItDpUser entity, @Param("ew") Wrapper<ItDpUser> wrapper);

    /**
     * 按主键删除（带数据权限注解）。
     *
     * @param id 主键
     * @return 影响行数
     */
    @DataPermission(deptTableAlias = "dp_it_dept", roleDeptTableAlias = "dp_it_role_dept")
    @Override
    int deleteById(@Param("id") Serializable id);

    /**
     * 按条件删除（带数据权限注解）。
     *
     * @param wrapper 删除条件
     * @return 影响行数
     */
    @DataPermission(deptTableAlias = "dp_it_dept", roleDeptTableAlias = "dp_it_role_dept")
    @Override
    int delete(@Param("ew") Wrapper<ItDpUser> wrapper);

    /**
     * 按主键批量删除（带数据权限注解）。
     *
     * @param coll 主键集合
     * @return 影响行数
     */
    @DataPermission(deptTableAlias = "dp_it_dept", roleDeptTableAlias = "dp_it_role_dept")
    @Override
    int deleteByIds(@Param("coll") Collection<?> coll);
}
