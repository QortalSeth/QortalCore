package org.qortal.test.repository;

import org.junit.Test;
import org.qortal.repository.hsqldb.HSQLDBDatabaseUpdates;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Exercises the case-55 widening migration directly against an in-memory HSQLDB schema.
 */
public class HSQLDBDatabaseUpdatesTests {

	@Test
	public void case55WidensArbitrarySizeColumnsAndIsIdempotent() throws Exception {
		try (Connection connection = DriverManager.getConnection("jdbc:hsqldb:mem:arbitrary-size-migration-" + System.nanoTime(), "SA", "");
			 Statement statement = connection.createStatement()) {
			statement.execute("CREATE TABLE DatabaseInfo (version INT, latest_signature_populated TINYINT DEFAULT 0 NOT NULL)");
			statement.execute("INSERT INTO DatabaseInfo (version) VALUES (55)");
			statement.execute("CREATE TABLE TradeBotStates (trade_private_key VARBINARY(32) PRIMARY KEY, "
					+ "funding_fee BIGINT DEFAULT NULL, funding_output_index INT DEFAULT 0 NOT NULL, funding_txid VARCHAR(64))");
			statement.execute("CREATE TABLE ArbitraryTransactions (signature VARBINARY(64) PRIMARY KEY, sender VARBINARY(32) NOT NULL, "
					+ "version TINYINT NOT NULL, service SMALLINT NOT NULL, is_data_raw BOOLEAN NOT NULL, data VARBINARY(256) NOT NULL, "
					+ "nonce INT DEFAULT 0 NOT NULL, size INT DEFAULT 0 NOT NULL, metadata_hash VARBINARY(32), "
					+ "name VARCHAR(128), update_method INTEGER DEFAULT 0 NOT NULL, secret VARBINARY(32), "
					+ "compression INTEGER DEFAULT 0 NOT NULL, identifier VARCHAR(64), created_when BIGINT NOT NULL)");
			statement.execute("CREATE INDEX ArbitraryServiceIndex ON ArbitraryTransactions (service)");
			statement.execute("CREATE INDEX ArbitraryNameCreatedIndex ON ArbitraryTransactions (name, created_when DESC)");
			statement.execute("CREATE TABLE ArbitraryResourcesCache (service SMALLINT NOT NULL, name VARCHAR(128) NOT NULL, "
					+ "identifier VARCHAR(64), size INT NOT NULL, status INTEGER DEFAULT 1, created_when BIGINT NOT NULL, "
					+ "updated_when BIGINT, PRIMARY KEY (service, name, identifier))");
			statement.execute("CREATE INDEX ArbitraryResourcesServiceIndex ON ArbitraryResourcesCache (service)");
			statement.execute("INSERT INTO ArbitraryTransactions (signature, sender, version, service, is_data_raw, data, size, created_when) "
					+ "VALUES (X'01', X'02', 5, 0, FALSE, X'03', -1407093152, 1000)");
			statement.execute("INSERT INTO ArbitraryResourcesCache (service, name, identifier, size, created_when) "
					+ "VALUES (0, 'name', 'identifier', 1073741824, 1000)");

			HSQLDBDatabaseUpdates.updateDatabase(connection);

			assertEquals(56, HSQLDBDatabaseUpdates.fetchDatabaseVersion(connection));
			assertBigIntColumn(connection, "ArbitraryTransactions", "0");
			assertBigIntColumn(connection, "ArbitraryResourcesCache", null);

			try (ResultSet row = statement.executeQuery("SELECT size FROM ArbitraryTransactions WHERE signature = X'01'")) {
				assertTrue(row.next());
				assertEquals(-1407093152L, row.getLong(1));
			}
			try (ResultSet row = statement.executeQuery("SELECT size FROM ArbitraryResourcesCache WHERE identifier = 'identifier'")) {
				assertTrue(row.next());
				assertEquals(1073741824L, row.getLong(1));
			}

			// New values beyond the 32-bit signed range must fit.
			statement.execute("INSERT INTO ArbitraryTransactions (signature, sender, version, service, is_data_raw, data, size, created_when) "
					+ "VALUES (X'04', X'02', 6, 0, FALSE, X'03', 5000000000, 2000)");
			try (ResultSet row = statement.executeQuery("SELECT size FROM ArbitraryTransactions WHERE signature = X'04'")) {
				assertTrue(row.next());
				assertEquals(5_000_000_000L, row.getLong(1));
			}

			// Existing indexes must survive the ALTER.
			assertIndexExists(connection, "ARBITRARYTRANSACTIONS", "ARBITRARYSERVICEINDEX");
			assertIndexExists(connection, "ARBITRARYTRANSACTIONS", "ARBITRARYNAMECREATEDINDEX");
			assertIndexExists(connection, "ARBITRARYRESOURCESCACHE", "ARBITRARYRESOURCESSERVICEINDEX");

			// Re-running the update must be a no-op.
			HSQLDBDatabaseUpdates.updateDatabase(connection);
			assertEquals(56, HSQLDBDatabaseUpdates.fetchDatabaseVersion(connection));
			assertBigIntColumn(connection, "ArbitraryTransactions", "0");
			assertBigIntColumn(connection, "ArbitraryResourcesCache", null);

			statement.execute("SHUTDOWN");
		}
	}

	private static void assertBigIntColumn(Connection connection, String tableName, String expectedDefault) throws Exception {
		try (ResultSet columns = connection.getMetaData().getColumns(null, "PUBLIC", tableName.toUpperCase(), "SIZE")) {
			assertTrue("Expected " + tableName + ".size to exist", columns.next());
			assertEquals("BIGINT", columns.getString("TYPE_NAME"));
			assertEquals("Expected NOT NULL preserved", "NO", columns.getString("IS_NULLABLE"));
			assertEquals("Expected DEFAULT preserved", expectedDefault, columns.getString("COLUMN_DEF"));
		}
	}

	private static void assertIndexExists(Connection connection, String tableName, String indexName) throws Exception {
		boolean found = false;
		try (ResultSet indexes = connection.getMetaData().getIndexInfo(null, "PUBLIC", tableName, false, false)) {
			while (indexes.next()) {
				if (indexName.equalsIgnoreCase(indexes.getString("INDEX_NAME"))) {
					found = true;
					break;
				}
			}
		}
		assertTrue("Expected index " + indexName + " on " + tableName, found);
	}

}
