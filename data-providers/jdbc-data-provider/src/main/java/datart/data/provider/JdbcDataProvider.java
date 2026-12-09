package datart.data.provider;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategy;
import datart.core.base.exception.Exceptions;
import datart.core.common.FileUtils;
import datart.core.common.MessageResolver;
import datart.core.data.provider.*;
import datart.data.provider.base.DataProviderException;
import datart.data.provider.calcite.SqlParserUtils;
import datart.data.provider.calcite.dialect.SqlStdOperatorSupport;
import datart.data.provider.jdbc.DataSourceFactory;
import datart.data.provider.jdbc.DataSourceFactoryDruidImpl;
import datart.data.provider.jdbc.JdbcDriverInfo;
import datart.data.provider.jdbc.JdbcProperties;
import datart.data.provider.jdbc.adapters.JdbcDataProviderAdapter;
import lombok.extern.slf4j.Slf4j;
import org.apache.calcite.sql.SqlDialect;
import org.apache.commons.lang3.StringUtils;
import org.springframework.util.CollectionUtils;
import org.yaml.snakeyaml.Yaml;

import javax.sql.DataSource;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.stream.Collectors;

@Slf4j
public class JdbcDataProvider extends DataProvider {

    public static final String DEFAULT_ADAPTER = "datart.data.provider.jdbc.adapters.JdbcDataProviderAdapter";

    private static final String JDBC_DRIVER_BUILD_IN = "/jdbc-driver.yml";

    private static final String JDBC_DRIVER_EXT = "config/jdbc-driver-ext.yml";

    public static final String DB_TYPE = "dbType";

    public static final String USER = "user";

    public static final String PASSWORD = "password";

    public static final String URL = "url";

    public static final String DRIVER_CLASS = "driverClass";

    public static final String ENABLE_SPECIAL_SQL = "enableSpecialSQL";

    private static final String I18N_PREFIX = "config.template.jdbc.";

    /**
     * 获取连接时最大等待时间（毫秒）
     */
    public static final Integer DEFAULT_MAX_WAIT = 5000;

    private final Map<String, JdbcDataProviderAdapter> cachedProviders = new ConcurrentSkipListMap<>();

    @Override
    public Object test(DataProviderSource source) {
        JdbcProperties jdbcProperties = conv2JdbcProperties(source);
        return ProviderFactory.createDataProvider(jdbcProperties, false).test(jdbcProperties);
    }

    @Override
    public Set<String> readAllDatabases(DataProviderSource source) throws SQLException {
        JdbcDataProviderAdapter adapter = matchProviderAdapter(source);
        return adapter.readAllDatabases();
    }

    @Override
    public Set<String> readTables(DataProviderSource source, String database) throws SQLException {
        JdbcDataProviderAdapter adapter = matchProviderAdapter(source);
        return adapter.readAllTables(database);
    }

    @Override
    public Set<Column> readTableColumns(DataProviderSource source, String database, String table) throws SQLException {
        JdbcDataProviderAdapter adapter = matchProviderAdapter(source);
        return adapter.readTableColumn(database, table);
    }

    @Override
    public Dataframe execute(DataProviderSource source, QueryScript script, ExecuteParam executeParam) throws Exception {
        JdbcDataProviderAdapter adapter = matchProviderAdapter(source);
        //If server aggregation is enabled, query the full data before performing server aggregation
        if (executeParam.isServerAggregate() && !script.isTest()) {
            return adapter.executeInLocal(script, executeParam);
        } else {
            return adapter.executeOnSource(script, executeParam);
        }
    }

    @Override
    public String getType() {
        try {
            return getBaseInfo().getType();
        } catch (IOException e) {
            log.error("The JDBC Data Provider configuration file resolves error", e);
        }
        return null;
    }

    private JdbcProperties conv2JdbcProperties(DataProviderSource config) {
        JdbcProperties jdbcProperties = new JdbcProperties();
        Object dbType = config.getProperties().get(DB_TYPE);
        if (dbType == null || StringUtils.isBlank(dbType.toString())) {
            Exceptions.tr(DataProviderException.class, "message.provider.jdbc.dbtype", "");
        }
        jdbcProperties.setDbType(dbType.toString());
        Object url = config.getProperties().get(URL);
        jdbcProperties.setUrl(url == null ? null : url.toString());
        Object user = config.getProperties().get(USER);
        if (user != null && StringUtils.isNotBlank(user.toString())) {
            jdbcProperties.setUser(user.toString());
        }
        Object password = config.getProperties().get(PASSWORD);
        if (password != null && StringUtils.isNotBlank(password.toString())) {
            jdbcProperties.setPassword(password.toString());
        }
        Object driverValue = config.getProperties().get(DRIVER_CLASS);
        jdbcProperties.setDriverClass(driverValue == null ? "" : driverValue.toString());

        Object enableSpecialSQL = config.getProperties().get(ENABLE_SPECIAL_SQL);

        if (enableSpecialSQL != null && "true".equals(enableSpecialSQL.toString())) {
            jdbcProperties.setEnableSpecialSql(true);
        }

        Object properties = config.getProperties().get("properties");
        if (properties != null) {
            if (properties instanceof Map) {
                Properties prop = new Properties();
                prop.putAll((Map) properties);
                jdbcProperties.setProperties(prop);
            }
        }
        ProviderFactory.enforceRegisteredDriver(jdbcProperties);
        return jdbcProperties;
    }

    private JdbcDataProviderAdapter matchProviderAdapter(DataProviderSource source) {
        JdbcDataProviderAdapter adapter;
        adapter = cachedProviders.get(source.getSourceId());
        if (adapter != null) {
            return adapter;
        }
        adapter = ProviderFactory.createDataProvider(conv2JdbcProperties(source), true);
        cachedProviders.put(source.getSourceId(), adapter);
        return adapter;
    }

    @Override
    public Set<StdSqlOperator> supportedStdFunctions(DataProviderSource source) {

        SqlDialect sqlDialect = matchProviderAdapter(source).getSqlDialect();

        if (!(sqlDialect instanceof SqlStdOperatorSupport)) {
            return super.supportedStdFunctions(source);
        }

        return ((SqlStdOperatorSupport) sqlDialect).supportedOperators();
    }

    @Override
    public boolean validateFunction(DataProviderSource source, String snippet) {
        try {
            SqlParserUtils.parseSnippet(snippet);
        } catch (Exception e) {
            Exceptions.e(e);
        }
        return true;
    }

    public DataProviderConfigTemplate getConfigTemplate() throws IOException {
        DataProviderConfigTemplate configTemplate = super.getConfigTemplate();
        for (DataProviderConfigTemplate.Attribute attribute : configTemplate.getAttributes()) {
            attribute.setDisplayName(MessageResolver.getMessage("config.template.jdbc." + attribute.getName()));
            if (attribute.getName().equals("dbType")) {
                List<JdbcDriverInfo> jdbcDriverInfos = ProviderFactory.loadDriverInfoFromResource();
                List<Object> dbInfos = jdbcDriverInfos.stream().map(info -> {
                    Properties properties = new Properties();
                    properties.setProperty(DB_TYPE, info.getDbType());
                    properties.setProperty(URL, info.getUrlPrefix() == null ? "" : info.getUrlPrefix());
                    properties.setProperty(DRIVER_CLASS, info.getDriverClass() == null ? "" : info.getDriverClass());
                    return properties;
                }).collect(Collectors.toList());
                attribute.setOptions(dbInfos);
            }
        }
        return configTemplate;
    }

    @Override
    public String getConfigDisplayName(String name) {
        return MessageResolver.getMessage(I18N_PREFIX + name);
    }

    @Override
    public String getConfigDescription(String name) {
        String message = MessageResolver.getMessage(I18N_PREFIX + name + ".desc");
        if (message.startsWith(I18N_PREFIX)) {
            return null;
        } else {
            return message;
        }
    }

    @Override
    public String getQueryKey(DataProviderSource config, QueryScript script, ExecuteParam executeParam) throws Exception {
        JdbcDataProviderAdapter adapter = matchProviderAdapter(config);
        return adapter.getQueryKey(script, executeParam);
    }

    @Override
    public void close() throws IOException {

    }

    public static DataSourceFactory<? extends DataSource> getDataSourceFactory() {
        return new DataSourceFactoryDruidImpl();
    }


    public static class ProviderFactory {

        public static JdbcDriverInfo enforceRegisteredDriver(JdbcProperties prop) {
            if (prop == null || StringUtils.isBlank(prop.getDbType())) {
                Exceptions.tr(DataProviderException.class, "message.provider.jdbc.dbtype", "");
            }
            String dbType = prop.getDbType().trim().toUpperCase();
            prop.setDbType(dbType);
            List<JdbcDriverInfo> driverInfos = loadDriverInfoFromResource().stream()
                    .filter(item -> dbType.equals(item.getDbType()))
                    .collect(Collectors.toList());
            if (driverInfos.isEmpty()) {
                Exceptions.tr(DataProviderException.class, "message.provider.jdbc.dbtype", dbType);
            }
            if (driverInfos.size() > 1) {
                Exceptions.msg("Duplicated dbType " + dbType);
            }
            JdbcDriverInfo registered = driverInfos.get(0);
            String registeredDriver = registered.getDriverClass() == null ? "" : registered.getDriverClass().trim();
            String requestedDriver = prop.getDriverClass() == null ? "" : prop.getDriverClass().trim();
            if (StringUtils.isNotBlank(requestedDriver) && !requestedDriver.equals(registeredDriver)) {
                Exceptions.tr(DataProviderException.class, "message.provider.jdbc.driver", dbType);
            }
            prop.setDriverClass(registeredDriver);
            String prefix = registered.getUrlPrefix() == null ? "" : registered.getUrlPrefix().trim();
            String url = prop.getUrl() == null ? "" : prop.getUrl().trim();
            if (StringUtils.isBlank(prefix) || prefix.length() > url.length()
                    || !url.regionMatches(true, 0, prefix, 0, prefix.length())) {
                Exceptions.tr(DataProviderException.class, "message.provider.jdbc.url", dbType);
            }
            prop.setUrl(url);
            registered.setDriverClass(registeredDriver);
            return registered;
        }

        public static JdbcDataProviderAdapter createDataProvider(JdbcProperties prop, boolean init) {
            JdbcDriverInfo driverInfo = enforceRegisteredDriver(prop);
            JdbcDataProviderAdapter adapter = null;
            try {
                if (StringUtils.isNotBlank(driverInfo.getAdapterClass())) {
                    try {
                        Class<?> aClass = Class.forName(driverInfo.getAdapterClass());
                        adapter = (JdbcDataProviderAdapter) aClass.newInstance();
                    } catch (Exception e) {
                        log.error("Jdbc adapter class (" + driverInfo.getAdapterClass() + ") load error.use default adapter");
                    }
                }
                if (adapter == null) {
                    adapter = (JdbcDataProviderAdapter) Class.forName(DEFAULT_ADAPTER).newInstance();
                }
            } catch (Exception e) {
                log.error("Jdbc adapter class load error ", e);
            }
            if (adapter == null) {
                Exceptions.tr(DataProviderException.class, "message.provider.jdbc.create.error", prop.getDbType());
            }
            if (init) {
                adapter.init(prop, driverInfo);
            }
            return adapter;
        }

        private static List<JdbcDriverInfo> loadDriverInfoFromResource() {

            ObjectMapper objectMapper = new ObjectMapper();
            objectMapper.setPropertyNamingStrategy(PropertyNamingStrategy.KEBAB_CASE);
            objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

            //Build in database types
            Map<String, Map<String, String>> buildIn = loadYml(JDBC_DRIVER_BUILD_IN);
            // user ext database types
            Map<String, Map<String, String>> extDrivers = loadYml(new File(FileUtils.concatPath(System.getProperty("user.dir"), JDBC_DRIVER_EXT)));
            if (!CollectionUtils.isEmpty(extDrivers)) {
                for (String key : extDrivers.keySet()) {
                    Map<String, String> driver = buildIn.get(key);
                    if (driver == null) {
                        buildIn.put(key, extDrivers.get(key));
                    } else {
                        driver.putAll(extDrivers.get(key));
                    }
                }
            }

            return buildIn.entrySet().stream().map(entry -> {
                try {
                    JdbcDriverInfo jdbcDriverInfo = objectMapper.convertValue(entry.getValue(), JdbcDriverInfo.class);
                    if (StringUtils.isBlank(jdbcDriverInfo.getAdapterClass())) {
                        jdbcDriverInfo.setAdapterClass(DEFAULT_ADAPTER);
                    }
                    // default to quote all identifiers ,  for support special column names and most databases
                    if (jdbcDriverInfo.getQuoteIdentifiers() == null) {
                        jdbcDriverInfo.setQuoteIdentifiers(true);
                    }
                    jdbcDriverInfo.setDbType(jdbcDriverInfo.getDbType().toUpperCase());
                    return jdbcDriverInfo;
                } catch (Exception e) {
                    log.error("DbType " + entry.getKey() + " driver read Exception", e);
                }
                return null;
            }).filter(Objects::nonNull).sorted(Comparator.comparing(JdbcDriverInfo::getDbType)).collect(Collectors.toList());
        }

        private static Map<String, Map<String, String>> loadYml(String file) {
            try (InputStream inputStream = ProviderFactory.class.getResourceAsStream(file)) {
                Yaml yaml = new Yaml();
                return yaml.loadAs(inputStream, HashMap.class);
            } catch (Exception e) {
                Exceptions.e(e);
            }
            return null;
        }

        private static Map<String, Map<String, String>> loadYml(File file) {
            try (InputStream inputStream = new FileInputStream(file)) {
                Yaml yaml = new Yaml();
                return yaml.loadAs(inputStream, HashMap.class);
            } catch (Exception e) {
                Exceptions.e(e);
            }
            return null;
        }

    }

    @Override
    public String getConfigFile() {
        return "jdbc-data-provider.json";
    }

    @Override
    public void resetSource(DataProviderSource source) {
        try {
            JdbcDataProviderAdapter adapter = cachedProviders.remove(source.getSourceId());
            if (adapter != null) {
                adapter.close();
            }
            log.info("jdbc source '{}-{}' updated, source has been reset", source.getSourceId(), source.getName());
        } catch (Exception e) {
            log.error("source reset error.", e);
        }
    }
}
