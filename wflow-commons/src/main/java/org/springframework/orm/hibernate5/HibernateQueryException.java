/*
 * Copyright 2002-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.springframework.orm.hibernate5;

import org.hibernate.QueryException;

import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.jspecify.annotations.Nullable;

/**
 * Hibernate-specific subclass of InvalidDataAccessResourceUsageException,
 * thrown on invalid HQL query syntax.
 *
 * <p>Joget keeps this class, removed in Spring 7, for plugin compatibility: plugins built against
 * Spring 6 still link. Spring 7's exception translation does not throw it, so a plugin's
 * {@code catch} of it compiles and links but never fires.
 *
 * @author Juergen Hoeller
 * @since 4.2
 */
@SuppressWarnings("serial")
public class HibernateQueryException extends InvalidDataAccessResourceUsageException {

	public HibernateQueryException(QueryException ex) {
		super(ex.getMessage(), ex);
	}

	/**
	 * Return the HQL query string that was invalid.
	 */
	@Nullable
	public String getQueryString() {
		QueryException cause = (QueryException) getCause();
		return (cause != null ? cause.getQueryString() : null);
	}

}
