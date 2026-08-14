package com.jiaoyou.emotion.db;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;

import static org.assertj.core.api.Assertions.assertThat;

class DatabaseSeedMigrationTest {

  @Test
  void flywayMigrationsCreateDemoData() {
    DataSource dataSource = new DriverManagerDataSource(
        "jdbc:h2:mem:seed_migration;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "sa",
        "");

    Flyway.configure()
        .dataSource(dataSource)
        .locations("classpath:db/migration")
        .load()
        .migrate();

    JdbcTemplate jdbcTemplate = new JdbcTemplate(dataSource);

    assertThat(countRows(jdbcTemplate, "users")).isEqualTo(4);
    assertThat(countRows(jdbcTemplate, "chat_messages")).isEqualTo(6);
    assertThat(countRows(jdbcTemplate, "user_memories")).isEqualTo(3);
    assertThat(countRows(jdbcTemplate, "emotion_checkins")).isEqualTo(5);
    assertThat(countRows(jdbcTemplate, "devices")).isEqualTo(2);
    assertThat(countRows(jdbcTemplate, "billing_plans")).isEqualTo(3);
    assertThat(countRows(jdbcTemplate, "admin_users")).isEqualTo(2);
  }

  private Integer countRows(JdbcTemplate jdbcTemplate, String tableName) {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + tableName, Integer.class);
  }
}
