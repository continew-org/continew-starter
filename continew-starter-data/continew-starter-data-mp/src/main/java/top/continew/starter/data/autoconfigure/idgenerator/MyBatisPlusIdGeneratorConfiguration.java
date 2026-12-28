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

package top.continew.starter.data.autoconfigure.idgenerator;

import cn.hutool.core.net.NetUtil;
import com.baomidou.mybatisplus.core.incrementer.DefaultIdentifierGenerator;
import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import me.ahoo.cosid.IdGenerator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ResolvableType;
import top.continew.starter.core.constant.PropertiesConstants;
import top.continew.starter.core.constant.StringConstants;
import top.continew.starter.data.idgenerator.MyBatisPlusCosIdIdentifierGenerator;

import jakarta.annotation.PostConstruct;

/**
 * MyBatis Plus ID 生成器配置
 *
 * @author Charles7c
 * @since 1.4.0
 */
// 这是 Spring 配置类，需由容器实例化以处理嵌套条件配置，并非工具类，故保留隐式公有构造
@SuppressWarnings("java:S1118")
@Configuration(proxyBeanMethods = false)
public class MyBatisPlusIdGeneratorConfiguration {

    private static final Logger LOGGER =
        LoggerFactory.getLogger(MyBatisPlusIdGeneratorConfiguration.class);

    private static final String ID_GENERATOR_TYPE_PROPERTY =
        PropertiesConstants.MYBATIS_PLUS_EXTENSION + StringConstants.DOT + "id-generator.type";

    /**
     * 使用雪花算法（使用网卡信息绑定雪花生成器，防止集群雪花 ID 重复）
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingBean(IdentifierGenerator.class)
    @ConditionalOnProperty(name = ID_GENERATOR_TYPE_PROPERTY, havingValue = "default",
        matchIfMissing = true)
    static class Default {

        @Bean
        public IdentifierGenerator identifierGenerator() {
            LOGGER.debug(
                "[ContiNew Starter] - Auto Configuration 'MyBatis Plus-IdGenerator-Default' completed initialization.");
            return new DefaultIdentifierGenerator(NetUtil.getLocalhost());
        }
    }

    /**
     * 使用 CosID
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnMissingBean(IdentifierGenerator.class)
    @ConditionalOnClass(IdGenerator.class)
    @ConditionalOnProperty(name = ID_GENERATOR_TYPE_PROPERTY, havingValue = "cosid")
    static class CosId {

        @Bean
        public IdentifierGenerator identifierGenerator() {
            LOGGER.debug(
                "[ContiNew Starter] - Auto Configuration 'MyBatis Plus-IdGenerator-CosId' completed initialization.");
            return new MyBatisPlusCosIdIdentifierGenerator();
        }
    }

    /**
     * 自定义
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = ID_GENERATOR_TYPE_PROPERTY,
        havingValue = "custom")
    static class Custom {

        @Bean
        @ConditionalOnMissingBean
        public IdentifierGenerator identifierGenerator() {
            if (LOGGER.isErrorEnabled()) {
                LOGGER.error(
                    "[ContiNew Starter] - When '{}' is 'custom', you must provide a bean of type '{}'.",
                    ID_GENERATOR_TYPE_PROPERTY, ResolvableType
                        .forClass(IdentifierGenerator.class));
            }
            throw new NoSuchBeanDefinitionException(IdentifierGenerator.class);
        }

        @PostConstruct
        public void postConstruct() {
            LOGGER.debug(
                "[ContiNew Starter] - Auto Configuration 'MyBatis Plus-IdGenerator-Custom' completed initialization.");
        }
    }
}
