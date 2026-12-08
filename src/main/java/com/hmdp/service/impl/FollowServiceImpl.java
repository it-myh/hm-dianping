package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.hmdp.dto.Result;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Follow;
import com.hmdp.entity.User;
import com.hmdp.mapper.FollowMapper;
import com.hmdp.service.IFollowService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.service.IUserService;
import com.hmdp.utils.UserHolder;
import jakarta.annotation.Resource;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static com.hmdp.utils.RedisConstants.USER_FOLLOW_KEY;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
public class FollowServiceImpl extends ServiceImpl<FollowMapper, Follow> implements IFollowService {
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Autowired
    private IUserService iUserService;

    @Override
    public Result follow(Long followUserId, Boolean isFollow) {
        // 1. 查看当前的登录用户
        Long userId = UserHolder.getUser().getId();
        // 2. 判断当前用户是否已经关注了该博客用户
        if(isFollow){
            // 2.1. 表示关注了,将其存入数据库
            Follow follow = new Follow();
            follow.setUserId(userId);
            follow.setFollowUserId(followUserId);
            boolean success = save(follow);
            if(success){
                stringRedisTemplate.opsForSet().add(USER_FOLLOW_KEY + userId, followUserId.toString());
            }
        }else {
            // 2.2. 表示取消关注, delete from tb_follow where user_id = ? and follow_user_id = ?
            boolean success = remove(new LambdaQueryWrapper<Follow>().eq(Follow::getUserId, userId).eq(Follow::getFollowUserId, followUserId));
            if (success) {
                stringRedisTemplate.opsForSet().remove(USER_FOLLOW_KEY + userId, followUserId.toString());
            }
        }
        return Result.ok();
    }

    @Override
    public Result isFollow(Long followUserId) {
        // 1. 获取当前登录用户
        Long userId = UserHolder.getUser().getId();
        // 2. 判断当前用户是否已经关注了该博客用户
        long count = query().eq("user_id", userId).eq("follow_user_id", followUserId).count();
        // 3. 返回判断结果
        return Result.ok(count > 0);
    }

    /**
     * 查看当前登录用户和指定用户之间的共同关注列表
     * @param id 要查询的用户id
     * @return 如果相互关注则返回共同关注的用户列表
     * @return
     */
    @Override
    public Result commonFollowees(Long id) {
        // 1. 创建用户关注列表的key
        Long userId = UserHolder.getUser().getId();
        String key = USER_FOLLOW_KEY + userId;
        String otherKey = USER_FOLLOW_KEY + id;
        // 2. 获取两个集合的交集
        Set<String> followIds = stringRedisTemplate.opsForSet().intersect(key, otherKey);
        if (followIds == null || followIds.isEmpty()) {
            return Result.ok(Collections.emptyList());  // 没有共同关注的用户,返回空列表
        }
        // 3. 获取共同关注的用户列表id
        List<Long> userIds = followIds.stream().map(Long::valueOf).collect(Collectors.toList());
        // 4. 根据ids查询共同关注的用户列表
        List<User> userList = iUserService.query().in("id", userIds).list();

        // 5. 将其转化为UserDTO
        List<UserDTO> userDTOList = userList.stream().map(user -> BeanUtil.copyProperties(user, UserDTO.class)).collect(Collectors.toList());

        // 6. 返回结果
        return Result.ok(userDTOList);
    }
}
