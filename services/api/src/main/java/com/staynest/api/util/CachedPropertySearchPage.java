package com.staynest.api.util;

import com.staynest.api.dto.response.PropertySummaryResponse;
import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.stream.Collectors;

/**
 * Serializable snapshot of one page of property-search results, stored in
 * the {@code property-search} cache instead of the {@link Page} itself.
 *
 * <p>A {@code PageImpl} cannot be the cached value: it has no Jackson
 * creator, so the Redis serializer used by {@code RedisConfig} can write it
 * but fails to read it back ("no Creators, like default constructor,
 * exist"). This wrapper carries exactly what {@link #toPage()} needs to
 * rebuild the page — content, total, page number/size and the sort orders
 * (each stored as {@code "property: DIRECTION"}).
 *
 * <p>Public {@code @AllArgsConstructor} mirrors the other DTOs: under
 * Jackson 3 only public constructors are implicit creators.
 */
@Getter
@AllArgsConstructor
public class CachedPropertySearchPage {

    private List<PropertySummaryResponse> content;
    private long totalElements;
    private int pageNumber;
    private int pageSize;
    private List<String> sortOrders;

    public static CachedPropertySearchPage from(Page<PropertySummaryResponse> page) {
        List<String> sorts = page.getPageable().getSort().get().map(order ->
                order.getProperty() + ": " + order.getDirection().name()
        ).collect(Collectors.toList());
        return new CachedPropertySearchPage(
                page.getContent(), page.getTotalElements(),
                page.getNumber(), page.getSize(), sorts);
    }

    public Page<PropertySummaryResponse> toPage() {
        Sort sort = Sort.unsorted();
        if (sortOrders != null && !sortOrders.isEmpty()) {
            sort = Sort.by(sortOrders.stream()
                    .map(entry -> {
                        String[] parts = entry.split(": ");
                        return new Sort.Order(Sort.Direction.fromString(parts[1]), parts[0]);
                    })
                    .toList());
        }
        return new PageImpl<>(content, PageRequest.of(pageNumber, pageSize, sort), totalElements);
    }
}
