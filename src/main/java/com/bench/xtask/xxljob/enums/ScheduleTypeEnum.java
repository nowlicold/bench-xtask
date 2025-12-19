package com.bench.xtask.xxljob.enums;


/**
 * @className ScheduleTypeEnum
 * @autor cold
 * @DATE 2021/6/30 1:35
 **/
public enum ScheduleTypeEnum {

    /**
     * schedule by cron
     */
    CRON("继续CRON表达式"),

    /**
     * schedule by fixed rate (in seconds)
     */
    FIX_RATE("基于固定时间"),
    ;
    private String message;
    ScheduleTypeEnum(String message){
        this.message = message;

    }
}
