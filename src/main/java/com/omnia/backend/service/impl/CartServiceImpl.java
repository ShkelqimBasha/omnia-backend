package com.omnia.backend.service.impl;

import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.dto.request.AddToCartRequest;
import com.omnia.backend.dto.request.UpdateCartItemRequest;
import com.omnia.backend.dto.response.CartResponse;
import com.omnia.backend.entity.Cart;
import com.omnia.backend.entity.CartItem;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.ProductVariant;
import com.omnia.backend.catalog.SizeStock;
import com.omnia.backend.entity.User;
import com.omnia.backend.mapper.CartMapper;
import com.omnia.backend.repository.CartItemRepository;
import com.omnia.backend.repository.CartRepository;
import com.omnia.backend.repository.ProductRepository;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.service.interfaces.CartService;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;

@Service
public class CartServiceImpl implements CartService {

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ProductActivityCounter activityCounter;

    /** Optional so the unit tests can build the service from its repositories only. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private CartReminders cartReminders;

    private final CartRepository cartRepository;
    private final CartItemRepository cartItemRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.omnia.backend.catalog.CatalogSettings catalogSettings;

    public CartServiceImpl(
            CartRepository cartRepository,
            CartItemRepository cartItemRepository,
            ProductRepository productRepository,
            UserRepository userRepository
    ) {
        this.cartRepository = cartRepository;
        this.cartItemRepository = cartItemRepository;
        this.productRepository = productRepository;
        this.userRepository = userRepository;
    }

    @Override
    @Transactional(readOnly = true)
    public CartResponse getCart() {
        User user = getCurrentUser();
        Cart cart = getOrCreateCart(user);
        List<CartItem> items = cartItemRepository.findByCartId(cart.getId());

        return CartMapper.toResponse(cart, items);
    }

    @Override
    @Transactional
    public CartResponse addToCart(AddToCartRequest request) {
        User user = getCurrentUser();
        Cart cart = getOrCreateCart(user);

        Product product = productRepository.findById(request.getProductId())
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));

        com.omnia.backend.catalog.PurchaseGuard.requirePurchasable(
                product, com.omnia.backend.catalog.CatalogSettings.carOnline(catalogSettings));

        // Sized products (clothing, shoes): one size per line, at most that size's stock.
        ProductVariant size = SizeStock.chosenSize(product, request.getVariantId());

        BigDecimal price = com.omnia.backend.catalog.Pricing.buyerPrice(product);

        CartItem cartItem = cartItemRepository
                .findByCartIdAndProductIdAndVariantId(
                        cart.getId(),
                        product.getId(),
                        request.getVariantId()
                )
                .orElse(null);

        int quantity = cartItem == null
                ? request.getQuantity()
                : Math.addExact(cartItem.getQuantity(), request.getQuantity());
        if (size != null) {
            SizeStock.requireAvailable(product, size, quantity);
        }

        if (cartItem == null) {
            cartItem = CartItem.builder()
                    .cart(cart)
                    .product(product)
                    .variantId(request.getVariantId())
                    .variant(size)
                    .quantity(quantity)
                    .price(price)
                    .build();
        } else {
            cartItem.setQuantity(quantity);
            cartItem.setPrice(price);
        }

        cartItemRepository.save(cartItem);
        if (activityCounter != null) {
            activityCounter.record(product.getId(), ProductActivityCounter.Metric.CART_ADD);
        }

        List<CartItem> items = cartItemRepository.findByCartId(cart.getId());
        remember(user, items);
        return CartMapper.toResponse(cart, items);
    }

    @Override
    @Transactional
    public CartResponse updateItem(Long itemId, UpdateCartItemRequest request) {
        User user = getCurrentUser();
        Cart cart = getOrCreateCart(user);

        CartItem item = cartItemRepository.findById(itemId)
                .orElseThrow(() -> new ResourceNotFoundException("Cart item not found"));

        if (!item.getCart().getId().equals(cart.getId())) {
            throw new org.springframework.security.access.AccessDeniedException("You are not allowed to update this cart item");
        }

        if (com.omnia.backend.catalog.ListingRules.kindOf(item.getProduct())
                == com.omnia.backend.enums.CategoryKind.CAR
                && request.getQuantity() != null && request.getQuantity() > 1) {
            throw new IllegalArgumentException("A car must be bought on its own, one per order");
        }
        if (item.getVariantId() != null && request.getQuantity() != null) {
            ProductVariant size = SizeStock.chosenSize(item.getProduct(), item.getVariantId());
            SizeStock.requireAvailable(item.getProduct(), size, request.getQuantity());
        }
        item.setQuantity(request.getQuantity());
        cartItemRepository.save(item);

        List<CartItem> items = cartItemRepository.findByCartId(cart.getId());
        remember(user, items);
        return CartMapper.toResponse(cart, items);
    }

    @Override
    @Transactional
    public void removeItem(Long itemId) {
        User user = getCurrentUser();
        Cart cart = getOrCreateCart(user);

        CartItem item = cartItemRepository.findById(itemId)
                .orElseThrow(() -> new ResourceNotFoundException("Cart item not found"));

        if (!item.getCart().getId().equals(cart.getId())) {
            throw new org.springframework.security.access.AccessDeniedException("You are not allowed to remove this cart item");
        }

        cartItemRepository.delete(item);
        if (cartReminders != null) {
            cartItemRepository.flush();
            remember(user, cartItemRepository.findByCartId(cart.getId()));
        }
    }

    @Override
    @Transactional
    public void clearCart() {
        User user = getCurrentUser();
        Cart cart = getOrCreateCart(user);

        cartItemRepository.deleteByCartId(cart.getId());
        if (cartReminders != null) {
            cartReminders.clear(user.getId());
        }
    }

    /** Keeps the cart reminder in step with the server cart: number of lines and the first line's product. */
    private void remember(User user, List<CartItem> items) {
        if (cartReminders == null) {
            return;
        }
        CartItem first = items.stream()
                .filter(item -> item.getId() != null)
                .min(java.util.Comparator.comparing(CartItem::getId))
                .orElse(items.isEmpty() ? null : items.get(0));
        Long productId = first == null || first.getProduct() == null ? null : first.getProduct().getId();
        cartReminders.cartChanged(user.getId(), items.size(), productId);
    }

    private Cart getOrCreateCart(User user) {
        return cartRepository.findByUserId(user.getId())
                .orElseGet(() -> cartRepository.save(
                        Cart.builder()
                                .user(user)
                                .build()
                ));
    }

    private User getCurrentUser() {
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        String usernameOrEmail = authentication.getName();

        return userRepository.findByEmail(usernameOrEmail)
                .or(() -> userRepository.findByUsername(usernameOrEmail))
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }
}