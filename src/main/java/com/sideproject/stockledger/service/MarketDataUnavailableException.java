package com.sideproject.stockledger.service;

/** 暫時抓不到證交所或櫃買中心的資料（網路錯誤、被暫時擋 IP 等），稍後再試（DR-102）。 */
public class MarketDataUnavailableException extends RuntimeException {

	public MarketDataUnavailableException(String message, Throwable cause) {
		super(message, cause);
	}

}
