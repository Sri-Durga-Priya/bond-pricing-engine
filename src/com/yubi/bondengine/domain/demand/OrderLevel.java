package com.yubi.bondengine.domain.demand;

/** Single price-quantity level in a bond order book (price per 100 face, quantity in units). */
public record OrderLevel(double price, double quantity) {}
