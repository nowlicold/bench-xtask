package com.bench.xtask.xxljob.register;

import com.bench.xtask.BenchDistributeTask;
import com.bench.xtask.DistributeTaskExecuter;
import com.bench.xtask.register.DistributeTaskRegister;
import com.bench.xtask.xxljob.XxlJobDistributeSchedulerWrapper;
import com.bench.xtask.xxljob.config.XxlJobProperties;
import com.bench.xtask.xxljob.enums.ScheduleTypeEnum;
import com.bench.xtask.xxljob.request.XxlJobGroupInitRequest;
import com.bench.xtask.xxljob.request.XxlJobTaskInfoRequest;
import com.xxl.job.core.biz.model.ReturnT;
import com.xxl.job.core.executor.XxlJobExecutor;
import com.xxl.job.core.executor.impl.XxlJobSimpleExecutor;
import com.xxl.job.core.handler.impl.MethodJobHandler;
import com.xxl.job.core.util.XxlJobRemotingUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

/**
 * @className DistributeTaskXxlJobRegister
 * @autor cold
 * @DATE 2021/6/29 21:20
 **/
@Component
@Slf4j
public class DistributeTaskXxlJobRegister implements DistributeTaskRegister {
    @Autowired
    private XxlJobProperties xxlJobProperties;
    @Autowired
    private ApplicationContext applicationContext;

    @Override
    public void registered(List<BenchDistributeTask> tasks) {
        Map<String, String> envMap = System.getenv();
        String taskEnabled = envMap.get("TASK_ENABLED");
        log.info("加载 TASK_ENABLED 环境变量 {}", taskEnabled);
        if (Boolean.parseBoolean(taskEnabled)) {
            // 对组/执行器进行初始化 有则返回，无则创建
            initXxlJobGroup();
            // 对组/执行器进行注册，让其生效
            registerJobGroup();

            // 对所有task进行注册
            // 【虚拟线程最佳实践】使用 ExecutorService + 虚拟线程（JDK 21+ 稳定 API）
            // 优势：每个任务一个虚拟线程，轻量级、高并发、无需线程池配置
            try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<Future<?>> futures = new ArrayList<>(tasks.size());

                // 提交所有过期任务到虚拟线程执行器
                for (BenchDistributeTask task : tasks) {
                    Future<?> future = executor.submit(() -> {
                        // 初始化task
                        initTask(task);
                        // 注册task
                        registerTask(task);
                        return task;
                    });
                    futures.add(future);
                }

                // 等待所有任务完成，并处理异常
                for (Future<?> future : futures) {
                    future.get();  // 阻塞等待，虚拟线程下开销极低
                }
            } catch (Exception e) {
                throw new RuntimeException("多线程执行注册xxlJob异常", e);
            }
        }
    }

    /**
     * 初始化jobgroup
     */
    private void initXxlJobGroup() {
        XxlJobGroupInitRequest request = new XxlJobGroupInitRequest();
        // 名称为 应用名字+execute
        request.setAppName(xxlJobProperties.getExecuterName());
        request.setTitle(xxlJobProperties.getExecuterName());

        String url = xxlJobProperties.getAdminAddresses() + xxlJobProperties.getBenchJobGroupInitUrl();
        ReturnT<?> returnT = XxlJobRemotingUtil.postBody(url, "", xxlJobProperties.getTimeOut(), request, String.class);
        if (returnT.getCode() != 200) {
            // 抛异常
            log.error("初始化xxlJobGroup异常，执行器=" + xxlJobProperties.getExecuterName());
            System.exit(SpringApplication.exit(applicationContext));
        }

    }

    private void registerJobGroup() {

        XxlJobSimpleExecutor xxlJobExecutor = new XxlJobSimpleExecutor();
        xxlJobExecutor.setAdminAddresses(xxlJobProperties.getAdminAddresses());
        xxlJobExecutor.setAppname(xxlJobProperties.getExecuterName());
        xxlJobExecutor.setAddress(xxlJobProperties.getAddress());
        xxlJobExecutor.setIp(xxlJobProperties.getIp());
        xxlJobExecutor.setPort(xxlJobProperties.getPort());
        xxlJobExecutor.setAccessToken(xxlJobProperties.getAccessToken());
        xxlJobExecutor.setLogPath(xxlJobProperties.getLogPath());
        xxlJobExecutor.setLogRetentionDays(xxlJobProperties.getLogRetentionDays());
        try {
            xxlJobExecutor.start();
        } catch (Exception e) {
            log.error("注册器注册异常={}", e.getMessage());
            throw new RuntimeException("注册xxlJobGroup异常executerName:" + xxlJobProperties.getExecuterName(), e);
        }
    }

    private void initTask(BenchDistributeTask task) {
        com.bench.xtask.annotation.DistributeTask annotationTask = org.springframework.core.annotation.AnnotationUtils.findAnnotation(task.getClass(), com.bench.xtask.annotation.DistributeTask.class);
        if (annotationTask == null) {
            // 直接抛异常
            throw new RuntimeException("分布式task" + task + "异常,请检查@DistributeTask配置");
        }
        // 请求地址
        String url = xxlJobProperties.getAdminAddresses() + xxlJobProperties.getBenchJobInfoInitUrl();
        // 属性设置
        XxlJobTaskInfoRequest xxlJobTaskInfoRequest = new XxlJobTaskInfoRequest();
        xxlJobTaskInfoRequest.setJobGroupAppName(xxlJobProperties.getExecuterName());
        xxlJobTaskInfoRequest.setJobDesc(xxlJobProperties.getAppCode() + "-" + task.getTaskName());
        if (annotationTask.cronExpression() != null && !annotationTask.cronExpression().isEmpty()) {
            xxlJobTaskInfoRequest.setScheduleType(ScheduleTypeEnum.CRON.name());
            xxlJobTaskInfoRequest.setScheduleConf(annotationTask.cronExpression());
        } else if (annotationTask.repeatIntervalMillseconds() > 0) {
            xxlJobTaskInfoRequest.setScheduleType(ScheduleTypeEnum.FIX_RATE.name());
            //毫秒为单位转化为秒
            int fixRateSecond = annotationTask.repeatIntervalMillseconds() / 1000;
            xxlJobTaskInfoRequest.setScheduleConf(String.valueOf(fixRateSecond));
        } else {
            // 没有执行时间即抛异常
            throw new RuntimeException("未知的触发器类型,task=" + task);

        }
        // 任务名称
        xxlJobTaskInfoRequest.setExecutorHandler(task.getTaskName());
        ReturnT<?> returnT = XxlJobRemotingUtil.postBody(url, "", xxlJobProperties.getTimeOut(), xxlJobTaskInfoRequest, String.class);
        if (returnT.getCode() != 200) {
            // 注册失败直接抛异常
            throw new RuntimeException("分布式task=" + task + "异常,注册xxlJobInfo时失败 returnT=" + returnT);

        }
    }

    private void registerTask(BenchDistributeTask task) {
        // 创建执行器
        DistributeTaskExecuter distributeTaskExecuter = new DistributeTaskExecuter();
        XxlJobDistributeSchedulerWrapper<DistributeTaskExecuter> wrapper = new XxlJobDistributeSchedulerWrapper<>(task, distributeTaskExecuter);

        try {
            Method executeMethod = wrapper.getClass().getMethod("execute", String.class);
            executeMethod.setAccessible(true);
            Method initMethod = null;
            Method destroyMethod = null;
            MethodJobHandler methodJobHandler = new MethodJobHandler(wrapper, executeMethod, initMethod, destroyMethod);

            // registry jobhandler
            XxlJobExecutor.registJobHandler(task.getTaskName(), methodJobHandler);
        } catch (NoSuchMethodException e) {
            throw new RuntimeException(e);
        }
    }


}
