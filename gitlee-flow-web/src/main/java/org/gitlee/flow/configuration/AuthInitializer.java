package org.gitlee.flow.configuration;
import org.gitlee.flow.core.service.UserService;
import org.slf4j.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
/** 首次启动（用户表为空）创建默认管理员，账号密码由环境变量 GF_ADMIN_USERNAME/GF_ADMIN_PASSWORD 配置。 */
@Component @Order(1)
public class AuthInitializer implements ApplicationRunner {
    private static final Logger log=LoggerFactory.getLogger(AuthInitializer.class);
    private final UserService users;
    @Value("${gitlee.auth.enabled:true}") private boolean enabled;
    @Value("${gitlee.auth.admin-username:admin}") private String adminUsername;
    @Value("${gitlee.auth.admin-password:admin123}") private String adminPassword;
    public AuthInitializer(UserService users){this.users=users;}
    @Override public void run(ApplicationArguments args){
        if(!enabled){ log.info("鉴权已关闭（gitlee.auth.enabled=false）"); return; }
        try{
            if(users.ensureAdmin(adminUsername,adminPassword))
                log.warn("已创建默认管理员账号 {}，请尽快登录修改密码（或用 GF_ADMIN_PASSWORD 预置）",adminUsername);
        }catch(Exception e){ log.warn("默认管理员初始化失败: {}",e.getMessage()); }
    }
}
