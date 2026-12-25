package io.github.wwt1733.relay;

import java.time.Clock;
import java.util.*;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import static io.github.wwt1733.relay.Task.*;

@Repository
public class JobStore {
    private final JdbcTemplate db;
    JdbcTemplate sql() { return db; }
    RowMapper<Job> mapper() { return jobs; }
    private final ObjectMapper json;
    private final boolean postgres;

    public JobStore(JdbcTemplate db,ObjectMapper json,DataSource ds) throws SQLException {
        this.db=db;
        this.json=json;
        try (var connection=ds.getConnection()) {
            postgres=connection.getMetaData().getDatabaseProductName().equals("PostgreSQL");
        }
    }

    // PostgreSQL current_timestamp is frozen at transaction start, even while waiting on a lock.
    long now() {
        return postgres ? db.queryForObject("select floor(extract(epoch from clock_timestamp())*1000)::bigint",Long.class)
                : Clock.systemUTC().millis();
    }

    <T> T one(List<T> rows) { return rows.stream().findFirst().orElseThrow(Missing::new); }

    private final RowMapper<Lane> lanes=(rs,n)->new Lane(rs.getString("lane_id"),rs.getInt("capacity"),
            rs.getBoolean("paused"),rs.getInt("lease_ms"),rs.getLong("revision"));

    public List<Lane> lanes() { return db.query("select * from lane order by lane_id",lanes); }
    public Lane lane(String lane,boolean lock) {
        return one(db.query("select * from lane where lane_id=?"+(lock?" for update":""),lanes,lane));
    }

    String encode(Map<String,String> body) {
        return json.writeValueAsString(new TreeMap<>(body));
    }

    private Map<String,String> decode(String body) {
        return json.readValue(body,new TypeReference<Map<String,String>>(){});
    }

    private final RowMapper<Job> jobs=(rs,n)->new Job(rs.getString("job_id"),rs.getString("lane_id"),
            rs.getString("request_key"),new Work(rs.getString("handler"),decode(rs.getString("payload")),
            rs.getInt("priority"),rs.getInt("max_attempts"),rs.getInt("backoff_ms")),rs.getLong("delay_ms"),
            State.valueOf(rs.getString("state")),rs.getInt("attempts"),rs.getLong("created_ms"),
            rs.getLong("due_ms"),rs.getObject("deadline_ms",Long.class),rs.getString("owner_id"),
            rs.getString("outcome"),rs.getLong("updated_ms"),rs.getString("replay_of"),rs.getLong("revision"));

    public Job job(String id,boolean lock) {
        return one(db.query("select * from task where job_id=?"+(lock?" for update":""),jobs,id));
    }

    public List<Job> recent(String lane,State state,int limit) {
        if (state==null) return db.query("""
                select * from task where lane_id=? order by updated_ms desc,job_id limit ?
                """,jobs,lane,limit);
        return db.query("""
                select * from task where lane_id=? and state=? order by updated_ms desc,job_id limit ?
                """,jobs,lane,state.name(),limit);
    }

    public List<History> log(String id) {
        return db.query("select * from task_history where job_id=? order by entry_id",
                (r,n)->new History(r.getLong("entry_id"),r.getLong("at_ms"),r.getString("action"),
                        r.getInt("attempt"),r.getString("actor"),r.getString("detail")),id);
    }

    public List<Stats> stats() {
        return db.query("select lane_id,state,count(*) from task group by lane_id,state",
                (r,n)->new Stats(r.getString(1),State.valueOf(r.getString(2)),r.getLong(3)));
    }

    void record(String id,long now,String action,int attempt,String actor,String detail) {
        db.update("insert into task_history(job_id,at_ms,action,attempt,actor,detail) values(?,?,?,?,?,?)",
                id,now,action,attempt,actor,detail);
    }
}
