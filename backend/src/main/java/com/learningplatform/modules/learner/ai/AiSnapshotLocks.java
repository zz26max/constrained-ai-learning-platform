package com.learningplatform.modules.learner.ai;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** Shared bounded, primary-index snapshot locks for analytics scenes. */
final class AiSnapshotLocks {
    private AiSnapshotLocks(){}
    // Table/condition SQL fragments must be constants at trusted call sites, never client input.
    static List<String> ids(JdbcTemplate jdbc,String table,String where,int limit,Object... args){
        var rows=jdbc.queryForList("SELECT id FROM "+table+" WHERE "+where+" ORDER BY id LIMIT "+(limit+1),String.class,args);
        if(rows.size()>limit)throw new GeneralAiScene.ContextChanged();
        return rows;
    }
    static void lockRows(JdbcTemplate jdbc,String table,List<String> ids,boolean exclusive){
        if(ids.isEmpty())return;
        var rows=jdbc.queryForList("SELECT id FROM "+table+" FORCE INDEX (PRIMARY) WHERE id IN ("+
                String.join(",",Collections.nCopies(ids.size(),"?"))+") ORDER BY id FOR "+(exclusive?"UPDATE":"SHARE"),
                String.class,ids.toArray());
        if(!ids.equals(rows))throw new GeneralAiScene.ContextChanged();
    }
    static String digest(String value){
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))).substring(0,32);}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
