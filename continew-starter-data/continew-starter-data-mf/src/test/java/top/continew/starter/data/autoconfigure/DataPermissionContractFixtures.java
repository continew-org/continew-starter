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

import static org.assertj.core.api.Assertions.assertThat;

import com.mybatisflex.core.FlexGlobalConfig;
import com.mybatisflex.core.datasource.FlexDataSource;
import com.mybatisflex.core.dialect.DbType;
import com.mybatisflex.core.dialect.DialectFactory;
import com.mybatisflex.core.dialect.IDialect;
import com.mybatisflex.core.query.CPI;
import com.mybatisflex.core.query.QueryWrapper;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import top.continew.starter.data.datapermission.DataPermissionCurrentUser;
import top.continew.starter.data.datapermission.DataPermissionDialect;
import top.continew.starter.data.datapermission.DataPermissionFilter;
import top.continew.starter.data.datapermission.DataScope;

import java.util.Set;
import javax.sql.DataSource;

/**
 * 数据权限自动配置契约测试共用的数据源、过滤器与方言断言工具。
 *
 * @author Charles7c
 * @since 3.1.0
 */
final class DataPermissionContractFixtures {

    private static final String DB_USER = "user";
    private static final String DB_PASSWORD = "password";
    private static final String DEFAULT_DATA_SOURCE_KEY = "default";

    private DataPermissionContractFixtures() {
    }

    static DataSource mysqlDataSource() {
        return new DriverManagerDataSource("jdbc:mysql://localhost:3306/test", DB_USER,
            DB_PASSWORD);
    }

    static DataSource postgresDataSource() {
        return new DriverManagerDataSource("jdbc:postgresql://localhost:5432/test", DB_USER,
            DB_PASSWORD);
    }

    static FlexDataSource mixedFlexDataSource(DbType defaultDbType, DbType... otherDbTypes) {
        FlexDataSource flexDataSource = new FlexDataSource(DEFAULT_DATA_SOURCE_KEY,
            dataSourceOf(defaultDbType), defaultDbType, false);
        for (int i = 0; i < otherDbTypes.length; i++) {
            flexDataSource.addDataSource("follower-" + i, dataSourceOf(otherDbTypes[i]),
                otherDbTypes[i], false);
        }
        return flexDataSource;
    }

    static DataSource dataSourceOf(DbType dbType) {
        if (dbType == DbType.POSTGRE_SQL) {
            return postgresDataSource();
        }
        if (dbType == DbType.MYSQL) {
            return mysqlDataSource();
        }
        if (dbType == DbType.ORACLE) {
            return new DriverManagerDataSource("jdbc:oracle:thin:@localhost:1521:test", DB_USER,
                DB_PASSWORD);
        }
        throw new IllegalArgumentException("Unsupported test db type: " + dbType);
    }

    static DataPermissionFilter deptFilter() {
        DataPermissionCurrentUser user = new DataPermissionCurrentUser();
        user.setUserId("1");
        user.setDeptId("10");
        user.setRoles(Set.of(new DataPermissionCurrentUser.CurrentUserRole("R1",
            DataScope.DEPT)));
        return new DataPermissionFilter() {

            @Override
            public boolean isFilter() {
                return true;
            }

            @Override
            public DataPermissionCurrentUser getCurrentUser() {
                return user;
            }
        };
    }

    static void assertHintedDataPermissionSql(DbType hintDbType, String whereCondition,
        String tableFragment) {
        DialectFactory.setHintDbType(hintDbType);
        try {
            IDialect dialect = DialectFactory.getDialect();
            assertThat(dialect).isInstanceOf(DataPermissionDialect.class);
            QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
            String sql = dialect.forSelectByQuery(queryWrapper);
            assertThat(sql).contains(tableFragment).contains(whereCondition);
            assertThat(CPI.getValueArray(queryWrapper)).containsExactly("10");
        } finally {
            DialectFactory.clearHintDbType();
        }
    }

    static void assertDefaultDataPermissionSql(String whereCondition, String tableFragment) {
        IDialect dialect = DialectFactory.getDialect();
        assertThat(dialect).isInstanceOf(DataPermissionDialect.class);
        QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
        String sql = dialect.forSelectByQuery(queryWrapper);
        assertThat(sql).contains(tableFragment).contains(whereCondition);
        assertThat(CPI.getValueArray(queryWrapper)).containsExactly("10");
    }

    static void assertRegisteredDialect(DbType dbType) {
        assertThat(FlexGlobalConfig.getDefaultConfig().getDbType()).isEqualTo(dbType);
        assertThat(DialectFactory.getDialect()).isInstanceOf(DataPermissionDialect.class);
        assertHintedDialectRegistered(DbType.MYSQL);
        assertHintedDialectRegistered(DbType.POSTGRE_SQL);
    }

    static void assertHintedDialectRegistered(DbType dbType) {
        DialectFactory.setHintDbType(dbType);
        try {
            IDialect dialect = DialectFactory.getDialect();
            assertThat(dialect).isInstanceOf(DataPermissionDialect.class);
            QueryWrapper queryWrapper = QueryWrapper.create().select("*").from("sys_user");
            String sql = dialect.forSelectByQuery(queryWrapper);
            if (dbType == DbType.POSTGRE_SQL) {
                assertThat(sql).contains("\"sys_user\"").doesNotContain("`");
            } else {
                assertThat(sql).contains("`sys_user`");
            }
        } finally {
            DialectFactory.clearHintDbType();
        }
    }

    static void assertNoDataPermissionDialect() {
        assertHintedNoDataPermissionDialect(DbType.MYSQL);
        assertHintedNoDataPermissionDialect(DbType.POSTGRE_SQL);
    }

    static void assertHintedNoDataPermissionDialect(DbType dbType) {
        DialectFactory.setHintDbType(dbType);
        try {
            assertThat(DialectFactory.getDialect())
                .isNotInstanceOf(DataPermissionDialect.class);
        } finally {
            DialectFactory.clearHintDbType();
        }
    }
}
