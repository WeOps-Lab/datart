/*
 * Datart
 * <p>
 * Copyright 2021
 * <p>
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 * <p>
 * http://www.apache.org/licenses/LICENSE-2.0
 * <p>
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package datart.data.provider.jdbc;

import com.alibaba.druid.pool.DruidDataSource;
import com.alibaba.druid.pool.DruidDataSourceFactory;
import datart.data.provider.JdbcDataProvider;
import lombok.extern.slf4j.Slf4j;

import javax.sql.DataSource;
import java.util.Map;
import java.util.Properties;

@Slf4j
public class DataSourceFactoryDruidImpl implements DataSourceFactory<DruidDataSource> {

    /**
     * Druid 1.2.4 applies {@code driverClassName} and {@code url} first, then
     * {@code druid.driverClassName} and {@code druid.url}. Either pair replaces
     * the driver and address already checked against the registered driver.
     */
    private static final String[] REGISTERED_CONNECTION_KEYS = {
            DruidDataSourceFactory.PROP_DRIVERCLASSNAME,
            DruidDataSourceFactory.PROP_URL,
            "druid.driverClassName",
            "druid.url"
    };

    @Override
    public DruidDataSource createDataSource(JdbcProperties jdbcProperties) throws Exception {
        Properties properties = configDataSource(jdbcProperties);
        DruidDataSource druidDataSource = (DruidDataSource) DruidDataSourceFactory.createDataSource(properties);
        pinRegisteredConnection(druidDataSource, jdbcProperties);
        druidDataSource.setBreakAfterAcquireFailure(true);
        druidDataSource.setConnectionErrorRetryAttempts(0);
        log.info("druid data source created ({})", druidDataSource.getName());
        return druidDataSource;
    }

    @Override
    public void destroy(DataSource dataSource) {
        ((DruidDataSource) dataSource).close();
    }

    private Properties configDataSource(JdbcProperties properties) {
        Properties pro = new Properties();
        //connect params
        pinRegisteredConnection(pro, properties);
        if (properties.getUser() != null) {
            pro.setProperty(DruidDataSourceFactory.PROP_USERNAME, properties.getUser());
        }
        if (properties.getPassword() != null) {
            pro.setProperty(DruidDataSourceFactory.PROP_PASSWORD, properties.getPassword());
        }
        pro.setProperty(DruidDataSourceFactory.PROP_MAXWAIT, JdbcDataProvider.DEFAULT_MAX_WAIT.toString());

        System.setProperty("druid.mysql.usePingMethod", "false");

        //opt config. Drop keys that select the driver or address; other pool settings still apply.
        Properties extras = properties.getProperties();
        if (extras != null) {
            for (Map.Entry<Object, Object> entry : extras.entrySet()) {
                if (overridesRegisteredConnection(entry.getKey())) {
                    continue;
                }
                pro.put(entry.getKey(), entry.getValue());
            }
        }
        pinRegisteredConnection(pro, properties);
        return pro;
    }

    private static void pinRegisteredConnection(Properties target, JdbcProperties source) {
        target.setProperty(DruidDataSourceFactory.PROP_DRIVERCLASSNAME, source.getDriverClass());
        target.setProperty(DruidDataSourceFactory.PROP_URL, source.getUrl());
    }

    private static void pinRegisteredConnection(DruidDataSource dataSource, JdbcProperties source) {
        dataSource.setDriverClassName(source.getDriverClass());
        dataSource.setUrl(source.getUrl());
    }

    static boolean overridesRegisteredConnection(Object key) {
        if (key == null) {
            return false;
        }
        String name = String.valueOf(key).trim();
        for (String pinned : REGISTERED_CONNECTION_KEYS) {
            if (pinned.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }
}
