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

package top.continew.starter.data.mf.it;

import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.logicdelete.LogicDeleteManager;
import com.mybatisflex.core.logicdelete.impl.IntegerLogicDeleteProcessor;
import org.junit.jupiter.api.BeforeAll;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.EnabledIfDockerAvailable;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import top.continew.starter.test.support.ContainerImages;

/**
 * MyBatis Flex PostgreSQL 集成测试基座：整个 Failsafe JVM 共享一个真实 PostgreSQL 容器与数据源。
 *
 * <p>测试表标识符与列名均使用小写非引号声明，与方言生成的双引号标识符匹配；测试表在每个
 * 测试类开始前按 PostgreSQL DDL 重建。</p>
 *
 * @author Charles7c
 * @since 3.1.0
 */
@EnabledIfDockerAvailable
abstract class PostgreSqlSupport extends DataPermissionItSupport {

    /**
     * 共享测试表：用户表（逻辑删除）、部门表（本部门及以下子查询）、角色部门关联表（自定义子查询）
     */
    private static final String DDL = """
        DROP TABLE IF EXISTS mf_it_user;
        CREATE TABLE mf_it_user (
          id BIGINT NOT NULL,
          username VARCHAR(64) NOT NULL,
          nickname VARCHAR(64) DEFAULT NULL,
          dept_id BIGINT DEFAULT NULL,
          create_user BIGINT DEFAULT NULL,
          deleted INT NOT NULL DEFAULT 0,
          PRIMARY KEY (id)
        );
        DROP TABLE IF EXISTS mf_it_dept;
        CREATE TABLE mf_it_dept (
          id BIGINT NOT NULL,
          ancestors VARCHAR(255) DEFAULT NULL,
          PRIMARY KEY (id)
        );
        DROP TABLE IF EXISTS mf_it_role_dept;
        CREATE TABLE mf_it_role_dept (
          role_id VARCHAR(64) NOT NULL,
          dept_id BIGINT NOT NULL,
          PRIMARY KEY (role_id, dept_id)
        );
        """;

    private static final PostgreSQLContainer POSTGRESQL =
        new PostgreSQLContainer(DockerImageName.parse(ContainerImages.POSTGRESQL_IMAGE));
    private static volatile DriverManagerDataSource postgresqlDataSource;

    /**
     * 启动共享的真实 PostgreSQL 容器、重建测试表，并固化 JVM 级 Flex 静态配置。
     *
     * <p>逻辑删除处理器取整数语义（0 未删 / 1 已删）。</p>
     */
    @BeforeAll
    static void startSharedPostgresql() {
        LogicDeleteManager.setProcessor(new IntegerLogicDeleteProcessor());
        if (postgresqlDataSource == null) {
            POSTGRESQL.start();
            postgresqlDataSource = new DriverManagerDataSource(POSTGRESQL.getJdbcUrl(), POSTGRESQL
                .getUsername(), POSTGRESQL.getPassword());
        }
        activateDataSource(postgresqlDataSource, DDL);
    }

    /**
     * 显式指定 Flex 数据库类型为 PostgreSQL，使方言解析命中模块自动配置注册的
     * {@code DataPermissionDialect}。
     */
    static void usePostgresqlDialect() {
        useDialect(DbType.POSTGRE_SQL);
    }
}
