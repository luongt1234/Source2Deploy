package com.source2deploy.infrastructureservice.sandbox;

import java.io.IOException;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.List;

import static com.source2deploy.infrastructureservice.sandbox.SandboxChangePlan.blocked;
import static com.source2deploy.infrastructureservice.sandbox.SandboxDatabaseTargets.Target;

/** One transaction per dedicated application database. The target ledger survives loss of the control transaction. */
final class PostgresSandboxMigration {
    static final long LOCK_KEY = 8230051901L;

    static final class Failed extends RuntimeException {
        final long version;
        Failed(long version) { this.version = version; }
    }

    private PostgresSandboxMigration() {}

    static void apply(Target target, List<SandboxChangePlan> plans) {
        var url = "jdbc:postgresql://" + target.host() + ":" + target.port() + "/" + target.databaseName()
                + "?connectTimeout=5&socketTimeout=30";
        try (var connection = DriverManager.getConnection(url, target.username(),
                Files.readString(target.passwordFile()).stripTrailing())) {
            connection.setAutoCommit(false);
            try (var sql = connection.createStatement()) {
                sql.execute("set local search_path = pg_catalog");
                sql.execute("set local lock_timeout = '3s'");
                sql.execute("set local statement_timeout = '15s'");
                if (!check(sql, "select pg_try_advisory_xact_lock(" + LOCK_KEY + ")")) throw new SandboxUnavailable();
                verifyRoles(connection, target);
                int applied = history(sql, plans);
                for (var plan : plans.subList(applied, plans.size())) {
                    if (plan.applied()) throw blocked();
                    execute(connection, sql, plan);
                }
                verifyColumns(sql, plans);
                permissions(sql, target, plans.getLast().writable());
                connection.commit();
            } catch (RuntimeException | SQLException failure) {
                connection.rollback();
                throw failure;
            }
        } catch (IOException failure) {
            throw new SandboxUnavailable();
        } catch (SQLException failure) {
            if (retryable(failure)) throw new SandboxUnavailable();
            throw new SandboxPolicy.Denied("DATABASE_DENIED");
        }
    }

    private static void verifyRoles(Connection connection, Target target) throws SQLException {
        try (var query = connection.prepareStatement("""
                select count(*)=2 from pg_roles r, pg_database d
                where d.datname=current_database() and r.rolname in (current_user, ?)
                  and r.rolcanlogin and not (r.rolsuper or r.rolcreatedb or r.rolcreaterole
                      or r.rolreplication or r.rolbypassrls)
                  and not exists (select 1 from pg_auth_members where member=r.oid)
                  and (r.rolname=current_user)=(r.oid=d.datdba)
                  and not exists (select 1 from aclexplode(coalesce(d.datacl,acldefault('d',d.datdba))) a
                                  where a.grantee=0)
                  and (r.rolname=current_user or not (has_database_privilege(r.oid,d.oid,'CREATE')
                      or has_schema_privilege(r.oid,'public','CREATE')))
                """)) {
            query.setString(1, target.runtimeRole());
            try (var rows = query.executeQuery()) {
                if (!rows.next() || !rows.getBoolean(1)) throw new SandboxPolicy.Denied("DATABASE_DENIED");
            }
        }
    }

    private static int history(Statement sql, List<SandboxChangePlan> plans) throws SQLException {
        if (check(sql, "select to_regnamespace('s2d_meta') is null")) {
            // Bootstrapping an existing database or reconstructing a missing ledger requires manual review.
            if (plans.getFirst().applied() || check(sql, """
                    select exists(select from pg_namespace where nspname not like 'pg_%'
                        and nspname not in ('information_schema','public'))
                    or exists(select from pg_class where relnamespace='public'::regnamespace)
                    """)) throw blocked();
            sql.execute("create schema s2d_meta");
            sql.execute("create schema s2d_app");
            sql.execute("""
                    create table s2d_meta.history(
                        version bigint primary key, digest text not null, applied_at timestamptz not null default now())
                    """);
        }
        if (!check(sql, """
                select count(*)=2 from pg_namespace where nspname in ('s2d_meta','s2d_app')
                  and nspowner=current_user::regrole
                """)) throw blocked();
        int applied = 0;
        try (var rows = sql.executeQuery("select version,digest from s2d_meta.history order by version")) {
            while (rows.next()) {
                if (applied >= plans.size() || rows.getLong(1) != applied + 1L
                        || !plans.get(applied).digest().equals(rows.getString(2))) throw blocked();
                applied++;
            }
        }
        return applied;
    }

    private static void execute(Connection connection, Statement sql, SandboxChangePlan plan) throws SQLException {
        try (var record = connection.prepareStatement("insert into s2d_meta.history(version,digest) values (?,?)")) {
            for (var command : plan.statements()) sql.execute(command.sql());
            record.setLong(1, plan.version());
            record.setString(2, plan.digest());
            record.executeUpdate();
        } catch (SQLException failure) {
            if (retryable(failure)) throw failure;
            throw new Failed(plan.version());
        }
    }

    private static void verifyColumns(Statement sql, List<SandboxChangePlan> plans) throws SQLException {
        var expected = new HashMap<String, String>();
        for (var plan : plans) {
            for (var operation : plan.statements()) expected.putAll(operation.columns());
        }
        try (var rows = sql.executeQuery("""
                select c.relname || '.' || a.attname, upper(format_type(a.atttypid, a.atttypmod)),
                       c.relowner=current_user::regrole and c.relkind='r' and
                       case when a.attname='id' then a.attnotnull and a.attidentity='a'
                            else not a.attnotnull and a.attidentity='' and not a.atthasdef end
                from pg_attribute a join pg_class c on a.attrelid=c.oid
                where c.relnamespace='s2d_app'::regnamespace and c.relkind in ('r','p','v','m','f')
                  and a.attnum>0 and not a.attisdropped
                """)) {
            while (rows.next()) {
                if (!rows.getBoolean(3) || !rows.getString(2).equals(expected.remove(rows.getString(1)))) throw blocked();
            }
        }
        if (!expected.isEmpty()) throw blocked();
    }

    private static boolean retryable(SQLException failure) {
        var state = failure.getSQLState();
        return state == null || state.startsWith("08") || state.startsWith("40") || state.startsWith("57")
                || state.equals("55P03") || state.equals("53300");
    }

    private static boolean check(Statement statement, String query) throws SQLException {
        try (var result = statement.executeQuery(query)) {
            return result.next() && result.getBoolean(1);
        }
    }

    private static void permissions(Statement sql, Target target, boolean writable) throws SQLException {
        // Identifiers are validated by SandboxDatabaseTargets. Only the operator can select this login.
        String role = "\"" + target.runtimeRole() + "\"";
        sql.execute("grant connect on database \"" + target.databaseName() + "\" to " + role);
        sql.execute("revoke all on schema s2d_meta,s2d_app from public," + role);
        sql.execute("revoke all on all tables in schema s2d_meta,s2d_app from public," + role);
        sql.execute("revoke all on all sequences in schema s2d_app from public," + role);
        sql.execute("grant usage on schema s2d_app to " + role);
        String privileges = writable ? "select,insert,update" : "select";
        sql.execute("grant " + privileges + " on all tables in schema s2d_app to " + role);
    }
}
