package com.omnia.backend.service.impl;
import com.omnia.backend.entity.*;
import com.omnia.backend.enums.UserStatus;
import com.omnia.backend.security.service.CurrentUserService;
import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.mapper.ProductMapper;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import org.springframework.security.access.AccessDeniedException;
import jakarta.persistence.EntityManager;
import java.sql.*;
import java.time.*;
import java.util.*;

@Service
public class NotificationInbox {
 private final JdbcTemplate jdbc;private final CurrentUserService current;private final EntityManager em;
 public NotificationInbox(JdbcTemplate jdbc,CurrentUserService current,EntityManager em){this.jdbc=jdbc;this.current=current;this.em=em;}
 // Identical current-access predicate for list, read-all and open. No client-supplied actor or company.
 static final String MANAGER="EXISTS (SELECT 1 FROM organization_members m JOIN organizations g ON g.id=m.organization_id WHERE m.user_id=? AND m.organization_id=n.organization_id AND m.status='ACTIVE' AND m.membership_role IN ('OWNER','ADMIN') AND g.status='ACTIVE')";
 static final String VISIBLE="n.recipient_id=? AND ((n.target_type='ORDER' AND EXISTS (SELECT 1 FROM orders o WHERE o.id=n.target_id AND (o.user_id=? OR ?=1 OR (o.organization_id=n.organization_id AND "+MANAGER+")))) OR (n.target_type='PRODUCT' AND EXISTS (SELECT 1 FROM products p WHERE p.id=n.target_id AND (p.organization_id=n.organization_id OR (p.organization_id IS NULL AND n.organization_id IS NULL)) AND (?=1 OR "+MANAGER+"))) OR (n.target_type='USER' AND ?=1 AND EXISTS (SELECT 1 FROM users t WHERE t.id=n.target_id AND t.deleted_at IS NULL)) OR (n.target_type='COMPANY' AND ?=1 AND EXISTS (SELECT 1 FROM organizations g WHERE g.id=n.target_id))"
  // Buyer notices: a price drop of a product that is still listed, and alerts of the recipient's own saved search.
  +" OR (n.category='BUYER' AND n.target_type='PRODUCT' AND EXISTS (SELECT 1 FROM products p WHERE p.id=n.target_id AND p.status='ACTIVE'))"
  +" OR (n.category='BUYER' AND n.target_type='SEARCH' AND EXISTS (SELECT 1 FROM saved_searches s WHERE s.id=n.target_id AND s.user_id=n.recipient_id))"
  // Cart reminders: the recipient's own cart, nothing else to check.
  +" OR (n.category='BUYER' AND n.target_type='CART')"
  // Chats: the buyer, the company's managers, or a platform admin (Omnia reads and writes any chat; SUPPORT chats have no company).
  +" OR (n.target_type='CHAT' AND EXISTS (SELECT 1 FROM chat_conversations c WHERE c.id=n.target_id AND c.organization_id<=>n.organization_id AND (c.buyer_id=? OR ?=1 OR "+MANAGER+")))"
  +" OR (n.target_type='CAMPAIGN' AND EXISTS (SELECT 1 FROM push_campaigns c WHERE c.id=n.target_id))"
  // Deliveries: only while the recipient is still an active courier of that order.
  +" OR (n.target_type='DELIVERY' AND EXISTS (SELECT 1 FROM order_deliveries d JOIN couriers c ON c.id=d.courier_id WHERE d.order_id=n.target_id AND c.user_id=n.recipient_id AND c.active=TRUE))"
  // Company invitations: only while the recipient's own invitation is still open.
  +" OR (n.target_type='INVITE' AND EXISTS (SELECT 1 FROM organization_members im WHERE im.id=n.target_id AND im.user_id=n.recipient_id AND im.invited_at IS NOT NULL))"
  // Server alerts (e.g. a failed off-site backup): only while the recipient is still a platform admin.
  +" OR (n.target_type='SERVER' AND n.category='SYSTEM' AND EXISTS (SELECT 1 FROM users su JOIN roles sr ON sr.id=su.role_id WHERE su.id=n.recipient_id AND su.deleted_at IS NULL AND sr.name IN ('ADMIN','SUPER_ADMIN')))"
  // Seller applications: the applicant's own, or any for a recipient who is a platform admin now.
  +" OR (n.target_type='APPLICATION' AND EXISTS (SELECT 1 FROM seller_applications sa WHERE sa.id=n.target_id AND (sa.user_id=n.recipient_id OR EXISTS (SELECT 1 FROM users ru JOIN roles rr ON rr.id=ru.role_id WHERE ru.id=n.recipient_id AND rr.name IN ('ADMIN','SUPER_ADMIN'))))))";
  /** Positional arguments for {@link #VISIBLE}, in placeholder order. */
 static List<Object> visibleArgs(long id,boolean admin){int a=admin?1:0;return new ArrayList<>(List.of(id,id,a,id,a,id,a,a,id,a,id));}
 public record Notice(long id,String kind,String category,String targetType,long targetId,Long organizationId,String label,String status,java.math.BigDecimal amount,java.math.BigDecimal previousAmount,Integer quantity,String createdAt,boolean read){}
 public record Page(List<Notice> items,long throughId,long unread,Long nextBefore){}
 private static final RowMapper<Notice> MAPPER=(r,i)->new Notice(r.getLong("id"),r.getString("kind"),r.getString("category"),r.getString("target_type"),r.getLong("target_id"),r.getObject("organization_id",Long.class),r.getString("label"),r.getString("status"),r.getBigDecimal("amount"),r.getBigDecimal("previous_amount"),r.getObject("quantity",Integer.class),r.getTimestamp("created_at").toLocalDateTime().toInstant(ZoneOffset.UTC).toString(),r.getTimestamp("read_at")!=null);
 private List<Object> actor(){User u=current.requireCurrentUser();if(u.getStatus()!=UserStatus.ACTIVE)throw new AccessDeniedException("Active account required");return visibleArgs(u.getId(),current.hasPlatformAdminAccess(u));}
 /** Feature token (header X-Omnia-Features) of clients that know how to show a cart reminder. */
 public static final String CART_FEATURE="cart-reminder";
 /** True when the comma-separated feature list names {@code cart-reminder} (case-insensitive, trimmed). */
 public static boolean showsCart(String features){if(features==null)return false;for(String token:features.split(","))if(token.trim().equalsIgnoreCase(CART_FEATURE))return true;return false;}
 /** For clients that sent no feature list (e.g. the released Android app): cart reminders are left out. */
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
 public Page list(String filter,long before){return list(filter,before,false);}
 /**
  * @param cart whether the client shows cart reminders (target CART). Without it they are neither listed nor counted
  *             as unread and do not move the read-all watermark: an older app would show them as something else.
  */
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
 public Page list(String filter,long before,boolean cart){
  if(!Set.of("all","unread","system").contains(filter)||before<0)throw new IllegalArgumentException("Invalid notification filter or cursor");
  var args=actor();String extra=filter.equals("unread")?" AND n.read_at IS NULL":filter.equals("system")?" AND n.category='SYSTEM'":"";
  String known=cart?"":" AND n.target_type<>'CART'";
  Long high=jdbc.queryForObject("SELECT COALESCE(MAX(n.id),0) FROM notification_inbox n WHERE "+VISIBLE+known,Long.class,args.toArray());
  Long unread=jdbc.queryForObject("SELECT COUNT(*) FROM notification_inbox n WHERE "+VISIBLE+known+" AND n.read_at IS NULL",Long.class,args.toArray());
  if(before>0){extra+=" AND n.id<?";args.add(before);}
  List<Notice> rows=jdbc.query("SELECT n.* FROM notification_inbox n WHERE "+VISIBLE+known+extra+" ORDER BY n.id DESC LIMIT 21",MAPPER,args.toArray());
  boolean more=rows.size()>20;if(more)rows=new ArrayList<>(rows.subList(0,20));return new Page(List.copyOf(rows),high==null?0:high,unread==null?0:unread,more?rows.get(rows.size()-1).id():null);
 }
 @Transactional public void readAll(long throughId){if(throughId<=0)throw new IllegalArgumentException("Invalid notification watermark");var args=actor();args.add(throughId);
  jdbc.update("UPDATE notification_inbox n SET read_at=COALESCE(read_at,UTC_TIMESTAMP(6)) WHERE "+VISIBLE+" AND n.id<=?",args.toArray());}
 @Transactional public Map<String,Object> open(long id){
  var args=actor();args.add(id);List<Notice> rows=jdbc.query("SELECT n.* FROM notification_inbox n WHERE "+VISIBLE+" AND n.id=?",MAPPER,args.toArray());
  if(rows.isEmpty())throw new ResourceNotFoundException("Notification or target unavailable");Notice n=rows.get(0);Map<String,Object> detail=new LinkedHashMap<>();detail.put("notification",n);
  // Only explicit safe fields; never serialize a User/Order entity or password/token relationships.
  switch(n.targetType()){
   case "ORDER" -> {Order o=em.find(Order.class,n.targetId());if(o==null)throw new ResourceNotFoundException("Order unavailable");detail.put("name","#"+o.getId());detail.put("status",o.getStatus().name());detail.put("amount",o.getTotalAmount());detail.put("organization",o.getOrganizationName()==null?"":o.getOrganizationName());
    detail.put("items",jdbc.queryForList("SELECT product_name AS name,quantity,subtotal FROM order_items WHERE order_id=? ORDER BY id",o.getId()));}
   case "PRODUCT" -> {Product p=em.find(Product.class,n.targetId());if(p==null)throw new ResourceNotFoundException("Product unavailable");Map<String,Object> product=new LinkedHashMap<>();product.put("id",p.getId());product.put("name",p.getName());product.put("description",safe(p.getDescription()));product.put("price",p.getPrice());product.put("discount",p.getDiscountPrice());product.put("categoryName",p.getCategory().getName());product.put("categoryId",p.getCategory().getId());product.put("brand",safe(p.getBrand()));product.put("status",p.getStatus().name());product.put("image",safe(ProductMapper.primaryImageUrl(p)));product.put("stock",p.getStock());detail.put("product",product);}
   case "USER" -> {User u=em.find(User.class,n.targetId());if(u==null)throw new ResourceNotFoundException("User unavailable");detail.put("name",safe(u.getFirstName())+" "+safe(u.getLastName()));detail.put("username",u.getUsername());detail.put("email",u.getEmail());detail.put("status",u.getStatus().name());}
   case "COMPANY" -> {Organization o=em.find(Organization.class,n.targetId());if(o==null)throw new ResourceNotFoundException("Company unavailable");detail.put("name",o.getName());detail.put("slug",o.getSlug());detail.put("description",safe(o.getDescription()));detail.put("status",o.getStatus().name());}
   case "SEARCH" -> {SavedSearch s=em.find(SavedSearch.class,n.targetId());if(s==null)throw new ResourceNotFoundException("Saved search unavailable");detail.put("name",s.getName());detail.put("filters",s.getFilters());detail.put("count",n.quantity()==null?0:n.quantity());}
   case "CART" -> {detail.put("name",n.label());detail.put("count",n.quantity()==null?0:n.quantity());detail.put("productId",n.targetId());}
   case "CHAT" -> {var chat=jdbc.queryForList("SELECT c.id,COALESCE(c.product_id,0) AS product_id,c.product_name,COALESCE(g.name,'Omnia') AS organization_name FROM chat_conversations c LEFT JOIN organizations g ON g.id=c.organization_id WHERE c.id=?",n.targetId());if(chat.isEmpty())throw new ResourceNotFoundException("Conversation unavailable");var c=chat.get(0);
    detail.put("conversationId",c.get("id"));detail.put("productId",c.get("product_id"));detail.put("name",c.get("product_name"));detail.put("organization",c.get("organization_name"));}
   case "CAMPAIGN" -> {var found=jdbc.queryForList("SELECT title,body,link_path FROM push_campaigns WHERE id=?",n.targetId());if(found.isEmpty())throw new ResourceNotFoundException("Campaign unavailable");var c=found.get(0);detail.put("name",c.get("title"));detail.put("body",c.get("body"));detail.put("link",c.get("link_path")==null?"":c.get("link_path"));}
   case "APPLICATION" -> {var found=jdbc.queryForList("SELECT store_name,seller_type,status,reject_reason,organization_id FROM seller_applications WHERE id=?",n.targetId());if(found.isEmpty())throw new ResourceNotFoundException("Application unavailable");var a=found.get(0);
    detail.put("name",a.get("store_name"));detail.put("sellerType",a.get("seller_type"));detail.put("status",a.get("status"));detail.put("reason",a.get("reject_reason")==null?"":a.get("reject_reason"));detail.put("organizationId",a.get("organization_id"));}
   case "INVITE" -> {detail.put("name",n.label());detail.put("organizationId",n.organizationId());}
   case "SERVER" -> {detail.put("name",n.label());detail.put("status",n.status()==null?"":n.status());}
   default -> throw new ResourceNotFoundException("Unsupported target");
  }
  jdbc.update("UPDATE notification_inbox SET read_at=COALESCE(read_at,UTC_TIMESTAMP(6)) WHERE id=? AND recipient_id=?",id,current.requireCurrentUser().getId());return detail;
 }
 private static String safe(String s){return s==null?"":s;}
}
