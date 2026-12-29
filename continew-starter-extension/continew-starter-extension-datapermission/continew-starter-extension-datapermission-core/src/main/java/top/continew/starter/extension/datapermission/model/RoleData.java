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

package top.continew.starter.extension.datapermission.model;

import top.continew.starter.extension.datapermission.enums.DataScope;

import java.util.Objects;

/**
 * 角色数据
 *
 * @author Charles7c
 * @since 1.1.0
 */
public class RoleData {

    /**
     * 角色 ID
     */
    private Long roleId;

    /**
     * 数据权限
     */
    private DataScope dataScope;

    /**
     * 创建角色数据实例
     */
    public RoleData() {
    }

    /**
     * 使用角色 ID 和数据权限范围创建实例
     *
     * @param roleId    角色 ID
     * @param dataScope 数据权限范围
     */
    public RoleData(Long roleId, DataScope dataScope) {
        this.roleId = roleId;
        this.dataScope = dataScope;
    }

    public Long getRoleId() {
        return roleId;
    }

    public void setRoleId(Long roleId) {
        this.roleId = roleId;
    }

    public DataScope getDataScope() {
        return dataScope;
    }

    public void setDataScope(DataScope dataScope) {
        this.dataScope = dataScope;
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        RoleData roleData = (RoleData) o;
        return Objects.equals(roleId, roleData.roleId) && dataScope == roleData.dataScope;
    }

    @Override
    public int hashCode() {
        return Objects.hash(roleId, dataScope);
    }
}
