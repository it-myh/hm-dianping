package com.hmdp.service.impl;

import cn.hutool.core.util.BooleanUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.entity.Blog;
import com.hmdp.entity.User;
import com.hmdp.mapper.BlogMapper;
import com.hmdp.service.IBlogService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.service.IUserService;
import com.hmdp.utils.SystemConstants;
import com.hmdp.utils.UserHolder;
import jakarta.annotation.Resource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

import static com.hmdp.utils.RedisConstants.BLOG_LIKED_KEY;

/**
 * <p>
 *  服务实现类
 * </p>
 *
 * @author 虎哥
 * @since 2021-12-22
 */
@Service
public class BlogServiceImpl extends ServiceImpl<BlogMapper, Blog> implements IBlogService {
    @Resource
    private IUserService userService;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @Override
    public Result queryHotBlog(Integer current) {
        // 根据用户查询
        Page<Blog> page = query()
                .orderByDesc("liked")
                .page(new Page<>(current, SystemConstants.MAX_PAGE_SIZE));
        // 获取当前页数据
        List<Blog> records = page.getRecords();
        records.forEach(blog -> {
            this.queryBlogUser(blog);//查询用户的姓名和图标，然后封装icon和name字段
            this.isBlogLiked(blog);//判断博客是否被点赞了,封装isLike字段
        });
        return Result.ok(records);
    }

    @Override
    public Result queryBlogById(Long id) {
        // 1.查询博客
        Blog blog = getById(id);
        // 2.查询用户的姓名和图标，然后封装icon和name字段
        queryBlogUser(blog);
        // 3.判断博客是否被点赞了,封装isLike字段
        isBlogLiked(blog);
        return Result.ok(blog);
    }

    private void isBlogLiked(Blog blog) {
        // 1.获取用户是否存在
        Long userId = UserHolder.getUser().getId();
        // 2. 判断用户是否点赞过了
        // 2.1. 从redis中查询用户是否点赞过了
        Boolean isLike = stringRedisTemplate.opsForSet().isMember(BLOG_LIKED_KEY + blog.getId(), userId.toString());
        // 2.2. 如果点赞过了，将isLike设置为true，否则设置为false
        blog.setIsLike(BooleanUtil.isTrue(isLike));
    }

    @Override
    public Result likeBlog(Long id) {
        // 1.获取用户是否存在
        Long userId = UserHolder.getUser().getId();
        if(userId == null){
            return Result.fail("请先登录！");
        }
        // 2.查询博客是否存在
        Blog blog = getById(id);
        if (blog == null) {
            return Result.fail("博客不存在");
        }
        // 3.判断用户是否点赞过了
        Boolean userLike = stringRedisTemplate.opsForSet().isMember(BLOG_LIKED_KEY + id, userId.toString());
        if(Boolean.TRUE.equals(userLike)){
            // 3.1.用户点赞过了，取消点赞
            boolean success = update().setSql("liked = liked - 1").eq("id", id).update();
            if(success){
                stringRedisTemplate.opsForSet().remove(BLOG_LIKED_KEY + id, userId.toString());
            }
            return Result.ok("已取消点赞");
        }else{
            // 3.2.用户没有点赞过，点赞点赞
            boolean success = update().setSql("liked = liked + 1").eq("id", id).update();
            // 3.3.将当前用户添加到给博客点赞的set集合中
            if(success){
                stringRedisTemplate.opsForSet().add(BLOG_LIKED_KEY + id, userId.toString());
            }
            return Result.ok("点赞成功");
        }
    }

    private void queryBlogUser(Blog blog) {
        Long userId = blog.getUserId();
        User user = userService.getById(userId);
        blog.setName(user.getNickName());
        blog.setIcon(user.getIcon());
    }
}
