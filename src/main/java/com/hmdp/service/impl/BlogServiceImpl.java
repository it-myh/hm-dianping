package com.hmdp.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.hmdp.dto.Result;
import com.hmdp.dto.ScrollResult;
import com.hmdp.dto.UserDTO;
import com.hmdp.entity.Blog;
import com.hmdp.entity.Follow;
import com.hmdp.entity.User;
import com.hmdp.mapper.BlogMapper;
import com.hmdp.service.IBlogService;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.hmdp.service.IFollowService;
import com.hmdp.service.IUserService;
import com.hmdp.utils.SystemConstants;
import com.hmdp.utils.UserHolder;
import jakarta.annotation.Resource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import static com.hmdp.utils.RedisConstants.BLOG_LIKED_KEY;
import static com.hmdp.utils.RedisConstants.FEED_KEY;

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
    @Resource
    private IFollowService followService;

    /**
     * 查询关注人的笔记
     * @param max 上一次查询的最小时间戳
     * @param offset 第一次查询时为0，之后每次查询时为上一次查询返回的offset
     * @return
     */
    @Override
    public Result queryBlogOfFollow(Long max, Integer offset) {
        // 1.获取当前用户
        Long userId = UserHolder.getUser().getId();
        // 2.查看当前用户的信箱，将信箱中的笔记按照时间戳排序
        Set<ZSetOperations.TypedTuple<String>> typedTuples = stringRedisTemplate.opsForZSet()
                .reverseRangeByScoreWithScores(FEED_KEY + userId, 0, max, offset, 2);
        // 3.判断信箱里面是否有笔记
        if (typedTuples == null || typedTuples.isEmpty()) {
            return Result.ok();
        }
        // 4.解析出来blogIds（用于展示笔记）和minScore(这里最小指的是下一次的max)和offset(下一次的offset)
        List<Long> blogIds = new ArrayList<>(typedTuples.size()); // 用于存储blogId
        int newOffset = 1;
        long minScore = 0;
        for (ZSetOperations.TypedTuple<String> tuple : typedTuples){ // 5,4,4,2,2
            String blogId = tuple.getValue();
            blogIds.add(Long.valueOf(blogId));
            long score = tuple.getScore().longValue();
            if(score == minScore){// 如果当前的时间撮等于最小值
                newOffset++;// 那么offset就加1
            }else{
                minScore = score; // 如果当前的时间撮不等于最小值，那么最小值就更新（应为大小是从大到小排序的）
                newOffset = 1; // 然后offset就重新计数
            }
        }
        // 5.然后根据ids查询blog
        List<Blog> blogs = query().in("id", blogIds).last("order by field(id, " + StrUtil.join(",", blogIds) + ")").list();
        for (Blog blog : blogs) {
            // 6.封装blog的用户信息，name和icon
            queryBlogUser(blog);
            // 7.判断blog是否被点赞了,封装isLike字段
            isBlogLiked(blog);
        }
        return Result.ok(new ScrollResult(blogs, minScore, newOffset));
    }

    /**
     * 保存笔记
     * @param blog 将笔记按照时间戳排序加入粉丝的feed流
     * @return
     */
    @Override
    public Result saveBlog(Blog blog) {
        // 1.获取登录用户
        Long userId = UserHolder.getUser().getId();
        blog.setUserId(userId);
        // 2.保存探店博文
        boolean isSuccess = save(blog);
        if (!isSuccess) {
            return Result.fail("保存笔记失败");
        }
        // 3.查询出粉丝
        List<Follow> followUser = followService.query().eq("follow_user_id", userId).list();
        // 4.将新的笔记推送给每一位粉丝
        for (Follow follow : followUser) {
            stringRedisTemplate.opsForZSet().add(FEED_KEY + follow.getUserId(), blog.getId().toString(), System.currentTimeMillis());
        }
        // 5.返回id
        return Result.ok(blog.getId());
    }

    @Override
    /**
     * 查询热门博客
     * @param current 当前页码
     * @return
     */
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
    /**
     * 查询博客
     * @param id 博客id
     * @return
     */
    public Result queryBlogById(Long id) {
        // 1.查询博客
        Blog blog = getById(id);
        // 2.查询用户的姓名和图标，然后封装icon和name字段
        queryBlogUser(blog);
        // 3.判断博客是否被点赞了,封装isLike字段
        isBlogLiked(blog);
        return Result.ok(blog);
    }


    /**
     * 点赞
     * @param id 博客id
     * @return
     */
    @Override
    public Result likeBlog(Long id) {
        // 1.获取用户是否存在
        UserDTO user = UserHolder.getUser();
        if(user == null){
            return Result.fail("请先登录！");
        }
        Long userId = user.getId();
        // 2.查询博客是否存在
        Blog blog = getById(id);
        if (blog == null) {
            return Result.fail("博客不存在");
        }
        // 3.判断用户是否点赞过了
        Double score = stringRedisTemplate.opsForZSet().score(BLOG_LIKED_KEY + id, userId.toString());
        if(score != null){
            // 3.1.用户点赞过了，取消点赞
            boolean success = update().setSql("liked = liked - 1").eq("id", id).update();
            if(success){
                stringRedisTemplate.opsForZSet().remove(BLOG_LIKED_KEY + id, userId.toString());
            }
            return Result.ok("已取消点赞");
        }else{
            // 3.2.用户没有点赞过，点赞点赞
            boolean success = update().setSql("liked = liked + 1").eq("id", id).update();
            // 3.3.将当前用户添加到给博客点赞的zset集合中
            if(success){
                stringRedisTemplate.opsForZSet().add(BLOG_LIKED_KEY + id, userId.toString(), System.currentTimeMillis());
            }
            return Result.ok("点赞成功");
        }
    }

    /**
     * 查询点赞用户排行榜
     * @param id 博客id
     * @return
     */
    @Override
    public Result queryBlogLikes(Long id) {
        // 1. 查询top5的点赞用户 zrange key 0 4
        Set<String> top5 = stringRedisTemplate.opsForZSet().range(BLOG_LIKED_KEY + id, 0, 4);
        if (top5 == null || top5.isEmpty()){
            return Result.ok(Collections.emptyList());
        }
        // 2. 解析出其中的用户id
        List<Long> ids = top5.stream().map(Long::valueOf).collect(Collectors.toList());
        String idsStr = StrUtil.join(",", ids);
        // 3. 根据用户id查询用户,封装用户信息为UserDTO,注意：查询用户时需要按照id的顺序进行查询（order by field(id, idsStr)）
        List<UserDTO> userDTOList = userService.query().in("id", ids).last("order by field(id, " + idsStr + ")").list()
                .stream().map(user -> BeanUtil.copyProperties(user, UserDTO.class)).collect(Collectors.toList());
        // 4. 返回用户信息
        return Result.ok(userDTOList);
    }

    /**
     * 查询博客用户
     * @param blog 封装了用户的name和icon的blog
     */
    private void queryBlogUser(Blog blog) {
        Long userId = blog.getUserId();
        User user = userService.getById(userId);
        blog.setName(user.getNickName());
        blog.setIcon(user.getIcon());
    }
    /**
     * 判断博客是否被点赞了,封装isLike字段
     * @param blog 博客
     */
    private void isBlogLiked(Blog blog) {
        UserDTO user = UserHolder.getUser();// 获取当前登录用户
        if(user == null){// 未登录
            return;
        }
        Long userId = user.getId();
        Double score = stringRedisTemplate.opsForZSet().score(BLOG_LIKED_KEY + blog.getId(), userId.toString());
        blog.setIsLike(score != null);
    }
}