package com.learningplatform.modules.learner.ai;

import com.learningplatform.common.api.ApiResponse;
import com.learningplatform.common.web.RequestIdFilter;
import com.learningplatform.modules.auth.dto.UserDTO;
import com.learningplatform.modules.auth.model.SessionIdentity;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ai")
public class AiController {
    private final AiFacade facade;
    public AiController(AiFacade facade) { this.facade = facade; }
    private UserDTO user(Authentication auth) { return ((SessionIdentity)auth.getPrincipal()).user(); }
    private ApiResponse<Object> response(Object data,HttpServletRequest req) {
        return new ApiResponse<>(data,(String)req.getAttribute(RequestIdFilter.ATTRIBUTE_NAME));
    }
    @GetMapping("/capabilities")
    public ApiResponse<Object> capabilities(Authentication auth,HttpServletRequest req,
            @RequestParam String scopeType,@RequestParam(required=false) String objectId,@RequestParam(required=false) String offeringId) {
        return response(facade.capabilities(user(auth),new AiScopeRef(scopeType,objectId,offeringId)),req);
    }
    @GetMapping("/conversations")
    public ApiResponse<Object> conversations(Authentication auth,HttpServletRequest req,
            @RequestParam String scopeType,@RequestParam(required=false) String objectId,@RequestParam(required=false) String offeringId,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize) {
        return response(facade.list(user(auth),new AiScopeRef(scopeType,objectId,offeringId),page,pageSize),req);
    }
    @PostMapping("/conversations")
    public ResponseEntity<ApiResponse<Object>> create(Authentication auth,HttpServletRequest req,@RequestBody Map<String,Object> b) {
        return ResponseEntity.status(201).body(response(facade.create(user(auth),b),req));
    }
    @GetMapping("/conversations/{conversationRef}/messages")
    public ApiResponse<Object> messages(Authentication auth,HttpServletRequest req,@PathVariable String conversationRef,
            @RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize) {
        return response(facade.messages(user(auth),conversationRef,page,pageSize),req);
    }
    @PostMapping("/conversations/{conversationRef}/messages")
    public ResponseEntity<ApiResponse<Object>> send(Authentication auth,HttpServletRequest req,@PathVariable String conversationRef,@RequestBody Map<String,Object> b) {
        return ResponseEntity.status(202).body(response(facade.send(user(auth),conversationRef,b),req));
    }
    @GetMapping("/requests/{requestRef}")
    public ApiResponse<Object> request(Authentication auth,HttpServletRequest req,@PathVariable String requestRef) {
        return response(facade.request(user(auth),requestRef),req);
    }
}
