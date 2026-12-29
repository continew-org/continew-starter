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

package top.continew.starter.data.autoconfigure;

import com.baomidou.mybatisplus.annotation.DbType;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.NestedConfigurationProperty;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.data.autoconfigure.idgenerator.MyBatisPlusIdGeneratorProperties;

/**
 * MyBatis Plus 扩展配置属性
 *
 * @author Charles7c
 * @since 1.0.0
 */
@ConfigurationProperties(PropertiesConstants.MYBATIS_PLUS_EXTENSION)
public class MyBatisPlusExtensionProperties {

    /**
     * 是否启用
     */
    private boolean enabled = false;

    /**
     * ID 生成器
     */
    @NestedConfigurationProperty
    private MyBatisPlusIdGeneratorProperties idGenerator;

    /**
     * 分页插件配置（默认启用，显式配置 {@code pagination.enabled=false} 可关闭）
     */
    private PaginationProperties pagination = new PaginationProperties();

    /**
     * 启用乐观锁插件
     */
    private boolean optimisticLockerEnabled = false;

    /**
     * 启用防全表更新与删除插件
     */
    private boolean blockAttackPluginEnabled = true;

    /**
     * 分页插件配置属性
     */
    public static class PaginationProperties {

        /**
         * 是否启用
         */
        private boolean enabled = true;

        /**
         * 数据库类型
         */
        private DbType dbType;

        /**
         * 是否溢出处理
         */
        private boolean overflow = false;

        /**
         * 单页分页条数限制（默认：-1 表示无限制）
         */
        private Long maxLimit = -1L;

        /**
         * 是否启用分页插件
         *
         * @return 是否启用
         */
        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public DbType getDbType() {
            return dbType;
        }

        public void setDbType(DbType dbType) {
            this.dbType = dbType;
        }

        /**
         * 是否溢出处理
         *
         * @return 是否溢出处理
         */
        public boolean isOverflow() {
            return overflow;
        }

        public void setOverflow(boolean overflow) {
            this.overflow = overflow;
        }

        public Long getMaxLimit() {
            return maxLimit;
        }

        public void setMaxLimit(Long maxLimit) {
            this.maxLimit = maxLimit;
        }
    }

    /**
     * 是否启用 MyBatis Plus 扩展
     *
     * @return 是否启用
     */
    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public MyBatisPlusIdGeneratorProperties getIdGenerator() {
        return idGenerator;
    }

    public void setIdGenerator(MyBatisPlusIdGeneratorProperties idGenerator) {
        this.idGenerator = idGenerator;
    }

    public PaginationProperties getPagination() {
        return pagination;
    }

    public void setPagination(PaginationProperties pagination) {
        this.pagination = pagination;
    }

    /**
     * 是否启用乐观锁插件
     *
     * @return 是否启用
     */
    public boolean isOptimisticLockerEnabled() {
        return optimisticLockerEnabled;
    }

    public void setOptimisticLockerEnabled(boolean optimisticLockerEnabled) {
        this.optimisticLockerEnabled = optimisticLockerEnabled;
    }

    /**
     * 是否启用防全表更新与删除插件
     *
     * @return 是否启用
     */
    public boolean isBlockAttackPluginEnabled() {
        return blockAttackPluginEnabled;
    }

    public void setBlockAttackPluginEnabled(boolean blockAttackPluginEnabled) {
        this.blockAttackPluginEnabled = blockAttackPluginEnabled;
    }
}
