deps to add (app/pom.xml):
  com.clickhouse:clickhouse-jdbc:0.6.5 (runtime client, all)
  org.testcontainers:clickhouse:1.20.4 (test)
compose service:
  clickhouse: image clickhouse/clickhouse-server:24.3-alpine, ports 8123/9000,
  volume for init sql /docker-entrypoint-initdb.d
