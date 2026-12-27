package vn.seatchain.tracking;

import io.swagger.v3.oas.models.*;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.*;

@Configuration
public class OpenApiConfig {
  @Bean
  public OpenAPI trackingApi() {
    return new OpenAPI().servers(java.util.List.of(new io.swagger.v3.oas.models.servers.Server().url("/")))
        .info(new Info().title("SeatChain Tracking API").version("1.0.0").description(
            "GPS và ETA theo chuyến. API gửi vị trí dùng token GPS; API nội bộ dùng khóa kết nối giữa hai backend."))
        .components(new Components()
            .addSecuritySchemes("gpsToken",
                new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER)
                    .name("X-Tracking-Token").description("Token GPS lấy bằng mã kết nối, không phải JWT đăng nhập."))
            .addSecuritySchemes("internalKey",
                new SecurityScheme().type(SecurityScheme.Type.APIKEY).in(SecurityScheme.In.HEADER)
                    .name("X-Internal-Key").description("Khóa nội bộ giống TRACKING_INTERNAL_KEY của hai backend.")));
  }
}
